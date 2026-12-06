package multiroom.tts.service;

import multiroom.api.exceptions.ExpectedRouteRefusalException;
import multiroom.api.exceptions.RouteAdmissionException;
import multiroom.api.model.ChimeInfo;
import multiroom.api.model.GroupId;
import multiroom.api.model.InputId;
import multiroom.api.model.OutputGroup;
import multiroom.api.model.OutputId;
import multiroom.api.model.RouteOptions;
import multiroom.api.model.SampleFormat;
import multiroom.api.model.TargetType;
import multiroom.api.services.ChimeService;
import multiroom.api.services.DeviceQueryService;
import multiroom.api.services.DeviceRegistryService;
import multiroom.api.services.RouteService;
import multiroom.tts.TtsErrorCode;
import multiroom.tts.TtsException;
import multiroom.tts.audio.AudioConverter;
import multiroom.tts.audio.TtsInputResolver;
import multiroom.tts.audio.WavFileWriter;
import multiroom.tts.cache.AudioCache;
import multiroom.tts.cache.CacheKey;
import multiroom.tts.config.PlaybackMode;
import multiroom.tts.cache.CacheWriteException;
import multiroom.tts.config.TtsProperties;
import multiroom.tts.metrics.SynthesisUsage;
import multiroom.tts.metrics.TtsMetrics;
import multiroom.tts.provider.ProviderRegistry;
import multiroom.tts.provider.RequestedSettings;
import multiroom.tts.provider.SynthesisRequest;
import multiroom.tts.provider.SynthesisResult;
import multiroom.tts.provider.SynthesisSettings;
import multiroom.tts.provider.TtsProvider;
import multiroom.tts.queue.AnnouncementQueueManager;
import multiroom.tts.queue.AnnouncementTask;
import multiroom.tts.queue.QueueRejectedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.UUID;
import java.util.function.Function;

/**
 * Orchestrates one announcement end to end (and, in {@link #warm}, storing a phrase's audio
 * without playing it): validate, resolve the target and provider, serve from
 * cache or synthesize and convert, then hand the routing step to the per-target queue. The
 * announcement joins its target alongside whatever already plays there, in duck-others or mix
 * mode ({@link PlaybackMode}); the host lowers and restores the other routes.
 *
 * <p>The target's native audio format is fixed at {@link SampleFormat#standard()} — this module
 * has no per-output format lookup, so every announcement converts to the one system-wide native
 * format (48 kHz stereo 16-bit PCM) regardless of which output ultimately plays it. The pipeline's
 * own per-route conversion covers whatever gap remains for a differently configured output.
 *
 * <p>This class's own work ends at {@code queueManager.enqueue}: it does not block for playback,
 * and does not unregister the ephemeral input — {@link
 * PlaybackCompletionListener} owns all three, because completion is only observable as {@code
 * RouteDestroyedEvent}.
 */
public class TtsService implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TtsService.class);
    private static final SampleFormat NATIVE_FORMAT = SampleFormat.standard();
    private static final String CACHE_WRITE_FAILED_MESSAGE =
            "The audio could not be stored in the cache; nothing was stored, and repeating the request is safe";

    private final TtsProperties properties;
    private final ProviderRegistry providerRegistry;
    private final AudioConverter audioConverter;
    private final AudioCache audioCache;
    private final TtsInputResolver inputResolver;
    private final DeviceRegistryService deviceRegistryService;
    private final DeviceQueryService deviceQueryService;
    private final RouteService routeService;
    private final ChimeService chimeService;
    private final PlaybackCompletionListener completionListener;
    private final AnnouncementQueueManager queueManager;
    private final TtsMetrics metrics;

    public TtsService(TtsProperties properties, ProviderRegistry providerRegistry, AudioConverter audioConverter,
                       AudioCache audioCache, TtsInputResolver inputResolver,
                       DeviceRegistryService deviceRegistryService, DeviceQueryService deviceQueryService,
                       RouteService routeService, ChimeService chimeService,
                       PlaybackCompletionListener completionListener, TtsMetrics metrics) {
        this.properties = properties;
        this.providerRegistry = providerRegistry;
        this.audioConverter = audioConverter;
        this.audioCache = audioCache;
        this.inputResolver = inputResolver;
        this.deviceRegistryService = deviceRegistryService;
        this.deviceQueryService = deviceQueryService;
        this.routeService = routeService;
        this.chimeService = chimeService;
        this.completionListener = completionListener;
        this.metrics = metrics;
        this.queueManager = new AnnouncementQueueManager(properties.getQueue().getMaxDepthPerTarget(),
                this::activate);
        // The hub loads its chimes before its ChimeService exists, so this in-process check is final
        String defaultChime = properties.getPlayback().getChime();
        if (defaultChime != null && !isKnownChime(defaultChime)) {
            log.warn("TTS_DEFAULT_CHIME_UNKNOWN chime={} loaded={}: announcements play without it",
                    defaultChime, loadedChimes());
        }
    }

    /**
     * Counts every answer exactly once, here rather than at each {@code throw}, so a new failure
     * path is counted without anyone remembering to.
     */
    public AnnounceResult speak(AnnounceCommand command) {
        String providerTag = providerTag(command.providerName());
        try {
            AnnounceResult result = announce(command);
            metrics.announcementAccepted(providerTag);
            return result;
        } catch (TtsException e) {
            String reason = e instanceof QueueRejectedException rejected ? rejected.tagValue() : TtsMetrics.NONE;
            metrics.announcementRejected(providerTag, e.getErrorCode().name(), reason);
            throw e;
        } catch (RuntimeException e) {
            metrics.announcementRejected(providerTag, TtsMetrics.INTERNAL, TtsMetrics.NONE);
            throw e;
        }
    }

    /**
     * Stores the audio of a phrase in the cache without playing it (TTS-010). Returns whether it was
     * already stored, in which case it counts as just used and no provider is called. Nothing is
     * queued, routed or pinned. The cache identity is the one {@link #speak} builds, so a later
     * announcement of the same text and settings is a hit.
     */
    public boolean warm(WarmCommand command) {
        String providerTag = providerTag(command.providerName());
        try {
            boolean cacheHit = storeWarmAudio(command);
            metrics.cacheWarmed(providerTag, cacheHit);
            return cacheHit;
        } catch (TtsException e) {
            metrics.cacheWarmFailed(providerTag, e.getErrorCode().name());
            throw e;
        } catch (RuntimeException e) {
            metrics.cacheWarmFailed(providerTag, TtsMetrics.INTERNAL);
            throw e;
        }
    }

    private boolean storeWarmAudio(WarmCommand command) {
        validateText(command.text());
        ResolvedAudio resolved = resolveAudio(command.text(), command.providerName(), command.voice(),
                command.language(), command.engine(), command.pitch(), command.speakingRate(),
                command.stylePrompt());
        // Not metrics.cacheLookup: that metric counts lookups made for announcements
        boolean cacheHit = audioCache.get(resolved.cacheKey()).isPresent();
        if (!cacheHit) {
            byte[] pcm = synthesizePcm(command.text(), resolved);
            storeOrFail(resolved.providerName(), resolved.cacheKey(), pcm);
        }
        log.info("TTS_CACHE_WARMED text.length={} provider={} cacheHit={}", command.text().length(),
                resolved.providerName(), cacheHit);
        return cacheHit;
    }

    /**
     * An entry can be evicted by its own store (larger than the cap, or a cache full of pinned
     * entries), so a path that no longer exists is a failed store too. Nothing is spilled to a
     * temporary file: a warm-up that stored nothing has done nothing.
     */
    private void storeOrFail(String providerName, CacheKey cacheKey, byte[] pcm) {
        Path stored;
        try {
            stored = audioCache.put(cacheKey, pcm);
        } catch (CacheWriteException e) {
            log.warn("TTS_CACHE_WARM_FAILED provider={} reason={}", providerName, e.getMessage());
            throw new TtsException(TtsErrorCode.CACHE_WRITE_FAILED, CACHE_WRITE_FAILED_MESSAGE, e);
        }
        if (!Files.exists(stored)) {
            log.warn("TTS_CACHE_WARM_FAILED provider={} reason=entry evicted by its own store", providerName);
            throw new TtsException(TtsErrorCode.CACHE_WRITE_FAILED, CACHE_WRITE_FAILED_MESSAGE);
        }
    }

    /**
     * A name the caller sent becomes a tag only if it is configured: anything else would let a
     * caller mint a new series per request.
     */
    private String providerTag(String requestedProvider) {
        if (requestedProvider == null) {
            return providerRegistry.defaultProviderName();
        }
        return providerRegistry.isConfigured(requestedProvider) ? requestedProvider : TtsMetrics.UNKNOWN;
    }

    private AnnounceResult announce(AnnounceCommand command) {
        validateText(command.text());
        PlaybackMode playbackMode = resolvePlaybackMode(command.playbackMode());
        // Resolved now, like the mode, so a queued announcement plays with the values in force when it
        // was requested
        Integer routeVolume = command.routeVolume() != null
                ? command.routeVolume() : properties.getPlayback().getRouteVolume();
        Double duckingLevelDb = resolveDuckingLevel(playbackMode, command.duckingLevelDb());
        String chime = resolveChime(command.chime());
        validateTargetExists(command.targetType(), command.targetName());

        ResolvedAudio resolved = resolveAudio(command.text(), command.providerName(), command.voice(),
                command.language(), command.engine(), command.pitch(), command.speakingRate(),
                command.stylePrompt());
        String providerName = resolved.providerName();
        CacheKey cacheKey = resolved.cacheKey();

        boolean cacheHit;
        boolean temporaryFile = false;
        Path audioFile;
        Optional<Path> cached = audioCache.get(cacheKey);
        metrics.cacheLookup(cached.isPresent());
        if (cached.isPresent()) {
            cacheHit = true;
            audioFile = cached.get();
            audioCache.pin(cacheKey);
            log.debug("TTS_CACHE_HIT text.length={} provider={}", command.text().length(), providerName);
        } else {
            cacheHit = false;
            log.debug("TTS_CACHE_MISS text.length={} provider={}", command.text().length(), providerName);
            byte[] pcm = synthesizePcm(command.text(), resolved);
            try {
                audioFile = audioCache.put(cacheKey, pcm);
                audioCache.pin(cacheKey);
            } catch (CacheWriteException e) {
                log.warn("Cache write failed ({}); spilling announcement to a temporary file", e.getMessage());
                audioFile = spillToTempFile(pcm);
                temporaryFile = true;
            }
        }

        UUID announcementId = UUID.randomUUID();
        InputId inputId = InputId.of("tts-" + announcementId);
        AnnouncementTask task = new AnnouncementTask(announcementId, inputId, command.targetType(),
                command.targetName(), audioFile, temporaryFile,
                playbackMode, temporaryFile ? null : cacheKey, routeVolume, duckingLevelDb, chime);

        String queueKey = queueKey(command.targetType(), command.targetName());
        int queueDepth;
        try {
            queueDepth = queueManager.enqueue(queueKey, task);
        } catch (RuntimeException e) {
            // The task was never handed to the queue, so nothing will ever release this
            // reservation via RouteDestroyedEvent — release it here instead of leaking it
            // for the life of the process (a permanently pinned cache entry, or an orphaned
            // spill file outside the cache directory). No route was touched, so none needs restoring.
            if (temporaryFile) {
                deleteQuietly(audioFile);
            } else {
                audioCache.unpin(cacheKey);
            }
            throw e;
        }
        metrics.trackQueue(command.targetType(), command.targetName(), () -> queueManager.depth(queueKey));
        log.info("TTS_REQUEST_RECEIVED announcementId={} target={} cacheHit={} queueDepth={}",
                announcementId, command.targetName(), cacheHit, queueDepth);

        return new AnnounceResult(announcementId, cacheHit, queueDepth);
    }

    /** The provider, resolved settings and cache identity of one piece of text, shared by announcing and warming. */
    private record ResolvedAudio(TtsProvider provider, String providerName, SynthesisSettings settings,
                                 CacheKey cacheKey) {
    }

    private ResolvedAudio resolveAudio(String text, String requestedProvider, String voice, String language,
                                       String engine, Double pitch, Double speakingRate, String stylePrompt) {
        String providerName = requestedProvider != null
                ? requestedProvider
                : providerRegistry.defaultProviderName();
        TtsProvider provider = requestedProvider != null
                ? providerRegistry.resolve(requestedProvider)
                : providerRegistry.resolveDefault();

        // Resolution is pure and runs before the cache lookup, so the key is built from the
        // resolved settings however the caller spelled them, and a hit costs no network work.
        // The *Key forms are the provider's decision; they are copied, never
        // interpreted, so this path knows no provider's defaults (Principle IV).
        SynthesisSettings settings = provider.resolveSettings(new RequestedSettings(
                voice, language, engine, pitch, speakingRate, stylePrompt));
        CacheKey cacheKey = new CacheKey(text, providerName, settings.engine(), settings.voiceKey(),
                settings.language(), settings.pitchKey(), settings.speakingRateKey(), NATIVE_FORMAT,
                settings.stylePrompt());
        return new ResolvedAudio(provider, providerName, settings, cacheKey);
    }

    /** Synthesizes, converts to the native format and counts the audio produced. */
    private byte[] synthesizePcm(String text, ResolvedAudio resolved) {
        Synthesized synthesized = synthesize(resolved.provider(), resolved.providerName(),
                new SynthesisRequest(text, resolved.settings(),
                        NATIVE_FORMAT.sampleRate(), NATIVE_FORMAT.channels()));
        byte[] pcm = audioConverter.convert(synthesized.result().audioData(), NATIVE_FORMAT);
        metrics.audioProduced(synthesized.usage(), audioSeconds(pcm));
        return pcm;
    }

    /** What one provider call produced, and the work it was asked for. */
    private record Synthesized(SynthesisResult result, SynthesisUsage usage) {
    }

    /**
     * The single call site of {@link TtsProvider#synthesize} for every provider type, so the
     * characters are counted here, once, before the provider is called: this is the point a
     * future monthly character budget will check. Format conversion stays outside the timer.
     */
    private Synthesized synthesize(TtsProvider provider, String providerName, SynthesisRequest request) {
        SynthesisUsage usage = SynthesisUsage.of(providerName, provider.type(),
                provider.billingTier(request.settings()), request.text(), request.settings().stylePrompt());
        log.debug("TTS_SYNTHESIS_STARTED provider={}", providerName);
        TtsMetrics.SynthesisTimer timer = metrics.synthesisStarted(usage);
        try {
            SynthesisResult result = provider.synthesize(request);
            timer.succeeded();
            log.info("TTS_SYNTHESIS_COMPLETED provider={}", providerName);
            return new Synthesized(result, usage);
        } catch (TtsException e) {
            timer.failed(e.getErrorCode());
            log.error("TTS_SYNTHESIS_ERROR provider={} code={}", providerName, e.getErrorCode());
            throw e;
        } catch (RuntimeException e) {
            timer.failed(TtsErrorCode.PROVIDER_ERROR);
            log.error("TTS_SYNTHESIS_ERROR provider={} code={}", providerName, TtsErrorCode.PROVIDER_ERROR, e);
            throw new TtsException(TtsErrorCode.PROVIDER_ERROR,
                    "Provider '" + providerName + "' failed: " + e.getMessage(), e);
        }
    }

    /** Exact, because the audio is already converted: bytes over bytes per second of the native format. */
    private static double audioSeconds(byte[] pcm) {
        return (double) pcm.length / (NATIVE_FORMAT.sampleRate() * NATIVE_FORMAT.bytesPerFrame());
    }

    /**
     * Invoked by the queue worker when this task's target frees up. Every failure, registering the
     * input included, ends through {@link #abandon}, which counts it and releases what the
     * announcement holds; the queue's own catch is left only for a failure inside that cleanup.
     *
     * <p>The announcement is tracked first so {@code abandon} can reach it. Tracking before the
     * route exists is safe: no {@code RouteDestroyedEvent} can name an input that has no route.
     */
    private void activate(AnnouncementTask task, Runnable onPlaybackComplete) {
        completionListener.track(task, onPlaybackComplete);
        boolean routeRequested = false;
        try {
            inputResolver.register(task.announcementId(), task.audioFile());
            var input = multiroom.api.model.AudioInputDefinition.builder()
                    .inputId(task.inputId())
                    .displayName("TTS announcement " + task.announcementId())
                    .uri("tts://" + task.announcementId())
                    .enabled(true)
                    .autoRemove(true)
                    .build();
            deviceRegistryService.registerInput(input);
            var options = RouteOptions.builder()
                    .joinMode(task.playbackMode().joinMode())
                    .routeVolume(task.routeVolume())
                    .duckingLevelDb(task.duckingLevelDb())
                    .chime(task.chime())
                    .removeInputIfStartFails(true)
                    .build();
            routeRequested = true;
            if (task.targetType() == TargetType.SINGLE_OUTPUT) {
                routeService.createRoute(task.inputId(), OutputId.of(task.targetName()), options);
            } else {
                routeService.createRoute(task.inputId(), GroupId.of(task.targetName()), options);
            }
            metrics.playbackStarted();
            log.info("TTS_PLAYBACK_STARTED announcementId={} target={}", task.announcementId(), task.targetName());
        } catch (RouteAdmissionException e) {
            // The host's own limits (route cap, input already on the output) — an expected
            // refusal, not a fault, so no stack trace.
            log.warn("TTS_PLAYBACK_REFUSED announcementId={} target={} output={} reason={}",
                    task.announcementId(), task.targetName(), e.getOutputId(), e.getReason());
            abandon(task, onPlaybackComplete, routeRequested);
        } catch (ExpectedRouteRefusalException e) {
            // The route was replaced or its source ended while it started: nothing to fix.
            log.debug("TTS_PLAYBACK_OVERTAKEN announcementId={} target={} kind={}",
                    task.announcementId(), task.targetName(), e.getKind());
            abandon(task, onPlaybackComplete, routeRequested);
        } catch (RuntimeException e) {
            log.error("TTS_PLAYBACK_FAILED announcementId={} target={}",
                    task.announcementId(), task.targetName(), e);
            abandon(task, onPlaybackComplete, routeRequested);
        }
    }

    /**
     * Ends an announcement whose input could not be registered, or whose route was refused or
     * failed to start. It is not retried: a late
     * announcement is worse than none. This path owns the end of such an announcement in both hub
     * orders: on 0.1.22 and later the hub publishes a {@code RouteDestroyedEvent} without a start
     * time for an admitted route that failed to start before {@code createRoute} throws, and the
     * listener leaves it tracked for {@code cancel} here; on 0.1.21 a failed start usually
     * publishes no event, and a refusal never does.
     *
     * <p>Once {@code createRoute} was called, the hub owns the input's removal: the route carries
     * {@code removeInputIfStartFails}, so core removes the {@code autoRemove} input when the start
     * fails, and this path must not, since a client may have promoted it meanwhile. Only when the
     * failure came before {@code createRoute} is reached does this path unregister the input; one
     * that is already gone, or was never registered, is tolerated. The
     * queue is signalled only when {@code cancel} removed the entry, so the end is handled once.
     */
    private void abandon(AnnouncementTask task, Runnable onPlaybackComplete, boolean routeRequested) {
        metrics.playbackFailed();
        boolean removed = completionListener.cancel(task.inputId());
        try {
            if (!routeRequested) {
                deviceRegistryService.unregisterInput(task.inputId());
            }
        } catch (IllegalArgumentException alreadyRemoved) {
            // The hub's only other IllegalArgumentException refuses a static input, which an
            // announcement's tts-<uuid> input never is, so this always means "already removed".
            log.debug("Ephemeral input {} was already removed", task.inputId());
        } catch (RuntimeException unregisterFailure) {
            log.warn("Failed to unregister ephemeral input {} after a failed activation",
                    task.inputId(), unregisterFailure);
        }
        if (removed) {
            onPlaybackComplete.run();
        } else {
            log.debug("End of announcement {} was already handled", task.announcementId());
        }
    }

    /**
     * A ducking level only means something when the announcement ducks: a request that names one for a
     * {@code mix} announcement is refused, and the configured default is simply not sent.
     */
    private Double resolveDuckingLevel(PlaybackMode mode, Double requested) {
        if (mode != PlaybackMode.DUCK_OTHERS) {
            if (requested != null) {
                throw new TtsException(TtsErrorCode.INVALID_REQUEST,
                        "duckingLevelDb applies only to playbackMode " + PlaybackMode.DUCK_OTHERS.configName());
            }
            return null;
        }
        return requested != null ? requested : properties.getPlayback().getDuckingLevelDb();
    }

    /**
     * A requested chime is checked now, against the hub's loaded chimes, because the route is created
     * later on the queue worker, where the hub's refusal could no longer reach the caller. A configured
     * default the hub has not loaded is dropped (warned about at start-up), so a missing sound file does
     * not silence every announcement.
     */
    private String resolveChime(String requested) {
        if (requested != null) {
            if (!isKnownChime(requested)) {
                throw new TtsException(TtsErrorCode.INVALID_REQUEST, requested.isBlank()
                        ? "chime must not be blank; leave it out for no opinion, or use '" + RouteOptions.NO_CHIME + "'"
                        : "Unknown chime '" + requested + "'. Loaded: " + loadedChimes());
            }
            return requested;
        }
        String configured = properties.getPlayback().getChime();
        return configured != null && isKnownChime(configured) ? configured : null;
    }

    private boolean isKnownChime(String id) {
        return RouteOptions.NO_CHIME.equals(id) || chimeService.exists(id);
    }

    private String loadedChimes() {
        return Stream.concat(chimeService.chimes().stream().map(ChimeInfo::id), Stream.of(RouteOptions.NO_CHIME))
                .collect(Collectors.joining(", "));
    }

    private PlaybackMode resolvePlaybackMode(String requested) {
        if (requested == null) {
            return properties.getPlayback().resolvedDefaultMode();
        }
        return PlaybackMode.fromName(requested).orElseThrow(() -> new TtsException(TtsErrorCode.INVALID_REQUEST,
                "Unknown playbackMode '" + requested + "'. Supported: " + PlaybackMode.supportedList()));
    }

    private void validateText(String text) {
        if (text == null || text.isBlank()) {
            throw new TtsException(TtsErrorCode.INVALID_REQUEST, "Text must not be blank");
        }
        if (text.length() > properties.getMaxTextLength()) {
            throw new TtsException(TtsErrorCode.INVALID_REQUEST, "Text length " + text.length()
                    + " exceeds maximum allowed length of " + properties.getMaxTextLength());
        }
    }

    private void validateTargetExists(TargetType targetType, String targetName) {
        if (targetType == TargetType.SINGLE_OUTPUT) {
            OutputId outputId = parseTargetId(OutputId::of, targetName);
            if (deviceQueryService.getOutput(outputId).isEmpty()) {
                throw new TtsException(TtsErrorCode.TARGET_NOT_FOUND,
                        "No output or output group named '" + targetName + "' found");
            }
        } else {
            OutputGroup group = deviceQueryService.getGroup(parseTargetId(GroupId::of, targetName)).orElseThrow(
                    () -> new TtsException(TtsErrorCode.TARGET_NOT_FOUND,
                            "No output or output group named '" + targetName + "' found"));
            if (group.getOutputIds().isEmpty()) {
                throw new TtsException(TtsErrorCode.TARGET_NOT_FOUND,
                        "Output group '" + targetName + "' has no outputs");
            }
        }
    }

    /**
     * A name that breaks the hub's ID rule cannot name any output or group, so it is answered as
     * not found rather than escaping as an {@code IllegalArgumentException} (a 500). Only the ID
     * construction is caught, so the same exception from anywhere else still surfaces as a bug.
     */
    private static <T> T parseTargetId(Function<String, T> parser, String targetName) {
        try {
            return parser.apply(targetName);
        } catch (IllegalArgumentException e) {
            throw new TtsException(TtsErrorCode.TARGET_NOT_FOUND,
                    "No output or output group named '" + targetName + "' found (not a valid ID)");
        }
    }

    private Path spillToTempFile(byte[] pcm) {
        try {
            Path tempFile = Files.createTempFile("multiroom-tts-", ".wav");
            WavFileWriter.write(tempFile, pcm, NATIVE_FORMAT);
            return tempFile;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Failed to delete abandoned temporary audio file {}", path, e);
        }
    }

    private static String queueKey(TargetType targetType, String targetName) {
        return targetType + ":" + targetName;
    }

    @Override
    public void start() {
        queueManager.start();
    }

    @Override
    public void stop() {
        queueManager.stop();
    }

    @Override
    public boolean isRunning() {
        return queueManager.isRunning();
    }
}
