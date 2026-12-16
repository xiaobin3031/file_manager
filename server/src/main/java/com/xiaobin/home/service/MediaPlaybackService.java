package com.xiaobin.home.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiaobin.home.config.FtpConfig;
import com.xiaobin.home.dto.media.MediaSessionDTO;
import com.xiaobin.home.dto.media.MediaSessionRequest;
import com.xiaobin.home.dto.media.MediaPlaybackProgressRequest;
import com.xiaobin.home.dto.media.MediaTrackDTO;
import com.xiaobin.home.entity.FileMediaInfo;
import com.xiaobin.home.entity.FileMediaPlayHistory;
import com.xiaobin.home.entity.FileMediaStream;
import com.xiaobin.home.entity.FileMediaVariant;
import com.xiaobin.home.entity.Files;
import com.xiaobin.home.repository.FileMediaInfoDao;
import com.xiaobin.home.repository.FileMediaPlayHistoryDao;
import com.xiaobin.home.repository.FileMediaStreamDao;
import com.xiaobin.home.repository.FileMediaVariantDao;
import com.xiaobin.home.repository.FilesDao;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
public class MediaPlaybackService {
    private static final String PROFILE_KEY = "h264-aac-lc-stereo-v4-fast-copy";
    private static final int STATUS_QUEUED = 0;
    private static final int STATUS_RUNNING = 1;
    private static final int STATUS_READY = 2;
    private static final int STATUS_FAILED = 3;

    private final FilesDao filesDao;
    private final FileMediaInfoDao mediaInfoDao;
    private final FileMediaPlayHistoryDao playHistoryDao;
    private final FileMediaStreamDao mediaStreamDao;
    private final FileMediaVariantDao variantDao;
    private final ObjectMapper objectMapper;
    private final FtpConfig ftpConfig;
    private final ExecutorService transcodeExecutor = Executors.newFixedThreadPool(2);
    private final ExecutorService subtitleExecutor = Executors.newFixedThreadPool(1);
    private final Map<String, PlaybackSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> jobs = new ConcurrentHashMap<>();
    private final Map<String, Process> ffmpegProcesses = new ConcurrentHashMap<>();
    private final java.util.Set<String> cancelledVariants = ConcurrentHashMap.newKeySet();
    private final Map<String, CompletableFuture<Path>> subtitleJobs = new ConcurrentHashMap<>();

    @Value("${media.ffmpeg-path:ffmpeg}")
    private String ffmpegPath;
    @Value("${media.ffprobe-path:ffprobe}")
    private String ffprobePath;
    @Value("${media.hls-cache-mode:memory}")
    private String hlsCacheMode;
    @Value("${media.hls-memory-path:/dev/shm/file-manager/media-play}")
    private String hlsMemoryPath;
    private Path memoryCacheRoot;

    public MediaPlaybackService(FilesDao filesDao,
                                FileMediaInfoDao mediaInfoDao,
                                FileMediaPlayHistoryDao playHistoryDao,
                                FileMediaStreamDao mediaStreamDao,
                                FileMediaVariantDao variantDao,
                                ObjectMapper objectMapper,
                                FtpConfig ftpConfig) {
        this.filesDao = filesDao;
        this.mediaInfoDao = mediaInfoDao;
        this.playHistoryDao = playHistoryDao;
        this.mediaStreamDao = mediaStreamDao;
        this.variantDao = variantDao;
        this.objectMapper = objectMapper;
        this.ftpConfig = ftpConfig;
    }

    @PostConstruct
    public void validateHlsCacheConfiguration() {
        if (isMemoryCacheMode()) {
            memoryCacheRoot = Path.of(hlsMemoryPath).toAbsolutePath().normalize();
            try {
                java.nio.file.Files.createDirectories(memoryCacheRoot);
                String storeType = java.nio.file.Files.getFileStore(memoryCacheRoot).type().toLowerCase();
                if (!storeType.equals("tmpfs") && !storeType.equals("ramfs") && !storeType.equals("memfs")) {
                    throw new IllegalStateException("media.hls-memory-path 必须位于 tmpfs/ramfs 内存文件系统，当前文件系统类型=" + storeType);
                }
            } catch (IOException e) {
                throw new IllegalStateException("无法初始化 HLS 内存缓存目录：" + memoryCacheRoot, e);
            }
        } else if ("disk".equalsIgnoreCase(hlsCacheMode)) {
            if (ftpConfig.getMediaPlayPath() == null || ftpConfig.getMediaPlayPath().isBlank()) {
                throw new IllegalStateException("磁盘缓存模式需要配置 ftp.media-play-path");
            }
        } else {
            throw new IllegalStateException("media.hls-cache-mode 仅支持 memory 或 disk");
        }
    }

    public MediaSessionDTO createSession(MediaSessionRequest request, Integer userId) {
        if (request.getFileId() == null) throw new IllegalArgumentException("fileId is required");
        Files file = filesDao.loadById(request.getFileId(), userId);
        if (file == null || file.getStoragePath() == null) throw new IllegalArgumentException("视频文件不存在或无权访问");
        File source = new File(file.getStoragePath());
        if (!source.isFile() || !source.canRead()) throw new IllegalArgumentException("视频文件不可读");

        FileMediaInfo info = probeIfNeeded(file, source);
        List<FileMediaStream> streams = mediaStreamDao.findByFileIdOrderByStreamIndexAsc(file.getId());
        List<FileMediaStream> audioStreams = streams.stream().filter(s -> "audio".equals(s.getStreamType())).toList();
        List<FileMediaStream> subtitleStreams = streams.stream().filter(s -> "subtitle".equals(s.getStreamType())).toList();
        if (info.getVideoStreamIndex() == null) throw new IllegalArgumentException("文件中没有可播放的视频轨道");
        FileMediaPlayHistory history = playHistoryDao.findByUserIdAndFileId(userId, file.getId()).orElse(null);

        Integer historyAudio = history == null ? null : history.getAudioStreamIndex();
        boolean historyAudioValid = historyAudio != null && (historyAudio == -1
                || audioStreams.stream().anyMatch(s -> s.getStreamIndex().equals(historyAudio)));
        int selectedAudio = request.getAudioStreamIndex() != null ? request.getAudioStreamIndex()
                : historyAudioValid ? historyAudio
                : audioStreams.stream().filter(s -> Boolean.TRUE.equals(s.getDefaultTrack())).map(FileMediaStream::getStreamIndex).findFirst()
                    .orElse(audioStreams.isEmpty() ? -1 : audioStreams.getFirst().getStreamIndex());
        if (selectedAudio != -1 && audioStreams.stream().noneMatch(s -> s.getStreamIndex().equals(selectedAudio))) {
            throw new IllegalArgumentException("所选音轨不存在");
        }

        Integer historySubtitle = history == null ? null : history.getSubtitleStreamIndex();
        boolean historySubtitleValid = historySubtitle != null && (historySubtitle == -1
                || subtitleStreams.stream().anyMatch(s -> s.getStreamIndex().equals(historySubtitle) && isSelectableSubtitle(s.getCodecName())));
        int selectedSubtitle = request.getSubtitleStreamIndex() != null ? request.getSubtitleStreamIndex()
                : historySubtitleValid ? historySubtitle
                : subtitleStreams.stream().filter(s -> Boolean.TRUE.equals(s.getDefaultTrack()) && isSelectableSubtitle(s.getCodecName()))
                    .map(FileMediaStream::getStreamIndex).findFirst().orElse(-1);
        int burnInSubtitleIndex = -1;
        if (selectedSubtitle != -1) {
            FileMediaStream subtitle = subtitleStreams.stream().filter(s -> s.getStreamIndex().equals(selectedSubtitle)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("所选字幕轨道不存在"));
            if (!isSelectableSubtitle(subtitle.getCodecName())) {
                throw new IllegalArgumentException("当前播放器暂不支持该字幕编码：" + subtitle.getCodecName());
            }
            if (isBitmapSubtitle(subtitle.getCodecName())) burnInSubtitleIndex = selectedSubtitle;
        }
        int selectedBurnInSubtitleIndex = burnInSubtitleIndex;

        String fingerprint = source.length() + ":" + source.lastModified();
        String variantKey = sha256(file.getId() + ":" + fingerprint + ":" + selectedAudio + ":" + selectedBurnInSubtitleIndex + ":" + PROFILE_KEY);
        FileMediaVariant variant = variantDao.findById(variantKey).orElseGet(() -> {
            FileMediaVariant created = new FileMediaVariant();
            created.setVariantKey(variantKey);
            created.setFileId(file.getId());
            created.setAudioStreamIndex(selectedAudio);
            created.setSubtitleStreamIndex(selectedBurnInSubtitleIndex);
            created.setProfileKey(PROFILE_KEY);
            created.setStatus(STATUS_QUEUED);
            created.setProgressPercent(BigDecimal.ZERO);
            return variantDao.save(created);
        });
        LocalDateTime now = LocalDateTime.now();
        if (variant.getLastAccessedAt() == null || variant.getLastAccessedAt().isBefore(now.minusMinutes(1))) {
            variant.setLastAccessedAt(now);
            variantDao.save(variant);
        }

        Path outputDir = cacheDirectory(file.getId(), variantKey);
        boolean cacheComplete = isCompleteHlsCache(outputDir);
        info.setHlsPath(outputDir.toString());
        info.setHlsCompleted(cacheComplete);
        mediaInfoDao.save(info);
        if (cacheComplete) {
            variant.setStatus(STATUS_READY);
            variant.setProgressPercent(BigDecimal.valueOf(100));
            variant.setManifestPath("index.m3u8");
        } else if (variant.getStatus() == STATUS_READY) {
            variant.setStatus(STATUS_QUEUED);
            variant.setProgressPercent(BigDecimal.ZERO);
            variant.setErrorMessage(null);
            variantDao.save(variant);
        }
        if (cacheComplete) variantDao.save(variant);
        else startTranscode(variantKey, file, info, selectedAudio, selectedBurnInSubtitleIndex, outputDir);

        long resumePositionMs = history == null || Boolean.TRUE.equals(history.getCompleted()) ? 0L
                : Math.max(0L, history.getPositionMs() == null ? 0L : history.getPositionMs());
        if (info.getDurationMs() != null && info.getDurationMs() > 0) {
            resumePositionMs = Math.min(resumePositionMs, Math.max(0L, info.getDurationMs() - 1000L));
        }
        String sessionId = UUID.randomUUID().toString();
        sessions.put(sessionId, new PlaybackSession(variantKey, file.getId(), userId, LocalDateTime.now(), info.getDurationMs(),
                selectedAudio, selectedSubtitle, resumePositionMs));
        purgeExpiredSessions();
        return sessionDto(sessionId, variant, info, audioStreams, subtitleStreams, selectedAudio, selectedSubtitle, resumePositionMs);
    }

    public MediaSessionDTO getSession(String sessionId) {
        PlaybackSession session = requireSession(sessionId);
        FileMediaVariant variant = variantDao.findById(session.variantKey()).orElseThrow(() -> new IllegalArgumentException("播放任务不存在"));
        FileMediaInfo info = mediaInfoDao.findById(session.fileId()).orElseThrow(() -> new IllegalArgumentException("媒体信息不存在"));
        List<FileMediaStream> streams = mediaStreamDao.findByFileIdOrderByStreamIndexAsc(session.fileId());
        return sessionDto(sessionId, variant, info,
                streams.stream().filter(s -> "audio".equals(s.getStreamType())).toList(),
                streams.stream().filter(s -> "subtitle".equals(s.getStreamType())).toList(),
                session.selectedAudioStreamIndex(), session.selectedSubtitleStreamIndex(), session.resumePositionMs());
    }

    public Path getHlsFile(String sessionId, String filename) {
        PlaybackSession session = requireSession(sessionId);
        if (filename == null || !filename.matches("[A-Za-z0-9_.-]+") || filename.contains("..")) {
            throw new IllegalArgumentException("无效的媒体分段路径");
        }
        FileMediaVariant variant = variantDao.findById(session.variantKey()).orElseThrow(() -> new IllegalArgumentException("播放任务不存在"));
        if (variant.getStatus() != STATUS_READY && variant.getStatus() != STATUS_RUNNING && variant.getStatus() != STATUS_QUEUED) {
            throw new IllegalStateException("媒体仍在准备中");
        }
        Path directory = cacheDirectory(session.fileId(), session.variantKey());
        Path path = directory.resolve(filename).normalize();
        if (!path.startsWith(directory)) throw new IllegalArgumentException("无效的媒体分段路径");
        if (!java.nio.file.Files.isRegularFile(path) && (variant.getStatus() == STATUS_RUNNING || variant.getStatus() == STATUS_QUEUED)) {
            // HLS may publish a playlist entry just before the corresponding segment is visible.
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
            while (System.nanoTime() < deadline && !java.nio.file.Files.isRegularFile(path)) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (!java.nio.file.Files.isRegularFile(path)) {
            log.warn("HLS file missing, sessionId={}, variantKey={}, filename={}, status={}, path={}",
                    sessionId, session.variantKey(), filename, variant.getStatus(), path);
            if (variant.getStatus() == STATUS_RUNNING || variant.getStatus() == STATUS_QUEUED) return null;
            throw new IllegalArgumentException("媒体分段不存在");
        }
        LocalDateTime now = LocalDateTime.now();
        if (variant.getLastAccessedAt() == null || variant.getLastAccessedAt().isBefore(now.minusMinutes(1))) {
            variant.setLastAccessedAt(now);
            variantDao.save(variant);
        }
        return path;
    }

    public Path getSubtitleFile(String sessionId, Integer streamIndex) {
        PlaybackSession session = requireSession(sessionId);
        FileMediaVariant variant = variantDao.findById(session.variantKey()).orElseThrow(() -> new IllegalArgumentException("播放任务不存在"));
        if ((variant.getStatus() != STATUS_READY && variant.getStatus() != STATUS_RUNNING) || streamIndex == null || streamIndex < 0) {
            throw new IllegalArgumentException("当前会话没有字幕");
        }
        boolean exists = mediaStreamDao.findById(new com.xiaobin.home.entity.FileMediaStreamId(session.fileId(), streamIndex))
                .filter(stream -> "subtitle".equals(stream.getStreamType()) && isSupportedTextSubtitle(stream.getCodecName())).isPresent();
        if (!exists) throw new IllegalArgumentException("字幕轨道不存在或暂不支持");
        Path path = cacheDirectory(session.fileId(), session.variantKey()).resolve("subtitle_" + streamIndex + ".vtt");
        if (!java.nio.file.Files.isRegularFile(path)) {
            Files file = filesDao.findById(session.fileId()).orElseThrow(() -> new IllegalArgumentException("视频文件不存在"));
            String jobKey = session.variantKey() + ":" + streamIndex;
            CompletableFuture<Path> conversion = subtitleJobs.computeIfAbsent(jobKey, ignored -> CompletableFuture.supplyAsync(() -> {
                try {
                    runCommand(List.of(ffmpegPath, "-hide_banner", "-y", "-i", file.getStoragePath(), "-map", "0:" + streamIndex,
                            "-c:s", "webvtt", "-f", "webvtt", path.toString()));
                    return path;
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            }, subtitleExecutor));
            conversion.whenComplete((unused, error) -> subtitleJobs.remove(jobKey, conversion));
            try {
                conversion.join();
            } catch (CompletionException e) {
                log.warn("Unable to convert subtitle track {} for fileId={}", streamIndex, session.fileId(), e.getCause());
                throw new IllegalStateException("字幕转换失败", e.getCause());
            }
        }
        if (!java.nio.file.Files.isRegularFile(path)) throw new IllegalArgumentException("字幕文件不存在");
        return path;
    }

    public void closeSession(String sessionId) {
        PlaybackSession closed = sessions.remove(sessionId);
        if (closed == null) return;
        boolean stillInUse = sessions.values().stream().anyMatch(session -> session.variantKey().equals(closed.variantKey()));
        if (!stillInUse) {
            cancelledVariants.add(closed.variantKey());
            Process process = ffmpegProcesses.get(closed.variantKey());
            if (process != null && process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
        }
    }

    @Transactional
    public void savePlaybackProgress(String sessionId, Integer userId, MediaPlaybackProgressRequest request) {
        PlaybackSession session = requireSession(sessionId);
        if (!session.userId().equals(userId)) throw new IllegalArgumentException("播放会话不存在或无权访问");

        long positionMs = Math.max(0L, request.getPositionMs() == null ? 0L : request.getPositionMs());
        Long durationMs = session.durationMs();
        if (durationMs != null && durationMs > 0) positionMs = Math.min(positionMs, durationMs);
        boolean completed = Boolean.TRUE.equals(request.getCompleted())
                || (durationMs != null && durationMs > 0 && positionMs >= durationMs - 3000L);

        FileMediaPlayHistory history = playHistoryDao.findByUserIdAndFileId(userId, session.fileId())
                .orElseGet(FileMediaPlayHistory::new);
        history.setUserId(userId);
        history.setFileId(session.fileId());
        history.setPositionMs(positionMs);
        history.setDurationMs(durationMs);
        history.setLastPlayedAt(LocalDateTime.now());
        history.setCompleted(completed);
        history.setAudioStreamIndex(request.getAudioStreamIndex() == null
                ? session.selectedAudioStreamIndex() : request.getAudioStreamIndex());
        history.setSubtitleStreamIndex(request.getSubtitleStreamIndex() == null
                ? session.selectedSubtitleStreamIndex() : request.getSubtitleStreamIndex());
        playHistoryDao.save(history);
    }

    @Transactional
    public void cleanupExpiredVariants() {
        LocalDateTime now = LocalDateTime.now();
        boolean memoryMode = isMemoryCacheMode();
        List<FileMediaVariant> expired = new ArrayList<>(variantDao.findByStatusAndLastAccessedAtBefore(
                STATUS_READY, now.minusHours(memoryMode ? 6 : 24 * 30)));
        expired.addAll(variantDao.findByStatusAndCompletedAtBefore(STATUS_FAILED, now.minusHours(memoryMode ? 1 : 24 * 2)));
        for (FileMediaVariant variant : expired) {
            String key = variant.getVariantKey();
            if (key == null || !key.matches("[a-fA-F0-9]{64}") || jobs.containsKey(key)) continue;
            try {
                deleteCacheDirectory(cacheDirectory(variant.getFileId(), key));
                variantDao.deleteById(key);
            } catch (Exception e) {
                log.warn("清理媒体缓存失败, variantKey={}", key, e);
            }
        }
    }

    private MediaSessionDTO sessionDto(String sessionId, FileMediaVariant variant, FileMediaInfo info,
                                       List<FileMediaStream> audioStreams, List<FileMediaStream> subtitleStreams,
                                       int selectedAudio, int selectedSubtitle, Long resumePositionMs) {
        int variantStatus = variant.getStatus() == null ? STATUS_QUEUED : variant.getStatus();
        boolean hasPlayableSegments = variantStatus == STATUS_RUNNING && hasPlayableSegments(variant.getFileId(), variant.getVariantKey());
        String status = switch (variantStatus) {
            case STATUS_RUNNING -> hasPlayableSegments ? "streaming" : "processing";
            case STATUS_READY -> "ready";
            case STATUS_FAILED -> "failed";
            default -> "queued";
        };
        String root = "/media-player/sessions/" + sessionId;
        String playlist = ("ready".equals(status) || "streaming".equals(status)) ? root + "/hls/index.m3u8" : null;
        boolean textSubtitle = selectedSubtitle >= 0 && subtitleStreams.stream().anyMatch(s -> s.getStreamIndex() == selectedSubtitle
                && isSupportedTextSubtitle(s.getCodecName()));
        String subtitle = "ready".equals(status) && textSubtitle ? root + "/subtitles/" + selectedSubtitle + ".vtt" : null;
        return new MediaSessionDTO(sessionId, status, variant.getProgressPercent(), playlist, subtitle,
                info.getDurationMs(), selectedAudio, selectedSubtitle,
                audioStreams.stream().map(this::toTrackDTO).toList(),
                subtitleStreams.stream().filter(s -> isSelectableSubtitle(s.getCodecName())).map(this::toTrackDTO).toList(),
                variant.getErrorMessage(), resumePositionMs);
    }

    private boolean hasPlayableSegments(Long fileId, String variantKey) {
        Path directory = cacheDirectory(fileId, variantKey);
        Path playlist = directory.resolve("index.m3u8");
        if (!java.nio.file.Files.isRegularFile(playlist)) return false;
        try (var paths = java.nio.file.Files.list(directory)) {
            return paths.anyMatch(path -> path.getFileName().toString().matches("segment_\\d+\\.ts")
                    && java.nio.file.Files.isRegularFile(path));
        } catch (IOException e) {
            return false;
        }
    }

    private boolean isCompleteHlsCache(Path directory) {
        Path playlist = directory.resolve("index.m3u8");
        if (!java.nio.file.Files.isRegularFile(playlist)) return false;
        try {
            List<String> lines = java.nio.file.Files.readAllLines(playlist, StandardCharsets.UTF_8);
            boolean ended = lines.stream().anyMatch("#EXT-X-ENDLIST"::equals);
            if (!ended) return false;
            int segmentCount = 0;
            for (String line : lines) {
                String entry = line.trim();
                if (entry.isEmpty() || entry.startsWith("#")) continue;
                if (!entry.matches("segment_\\d+\\.ts")) return false;
                Path segment = directory.resolve(entry).normalize();
                if (!segment.startsWith(directory) || !isCompleteTsFile(segment)) return false;
                segmentCount++;
            }
            return segmentCount > 0;
        } catch (IOException e) {
            log.warn("Unable to validate HLS cache at {}", playlist, e);
            return false;
        }
    }

    private HlsResumePoint prepareResume(Path outputDir) throws IOException {
        java.nio.file.Files.createDirectories(outputDir);
        Path playlist = outputDir.resolve("index.m3u8");
        long nextFileNumber = 0;
        try (var files = java.nio.file.Files.list(outputDir)) {
            nextFileNumber = files.map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("segment_\\d+\\.ts"))
                    .mapToLong(name -> {
                        try { return Long.parseLong(name.substring(8, name.length() - 3)); }
                        catch (NumberFormatException e) { return -1L; }
                    }).max().orElse(-1L) + 1L;
        }
        if (!java.nio.file.Files.isRegularFile(playlist)) return new HlsResumePoint(0, nextFileNumber, false);

        List<String> sourceLines = java.nio.file.Files.readAllLines(playlist, StandardCharsets.UTF_8);
        List<String> retained = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        double resumeSeconds = 0;
        int segmentCount = 0;
        boolean hasGap = false;
        for (String line : sourceLines) {
            String entry = line.trim();
            if (entry.equals("#EXT-X-ENDLIST")) continue;
            if (entry.isEmpty() || entry.startsWith("#")) {
                pending.add(line);
                continue;
            }
            if (!entry.matches("segment_\\d+\\.ts")) {
                hasGap = true;
                break;
            }
            Path segment = outputDir.resolve(entry).normalize();
            if (!segment.startsWith(outputDir) || !isCompleteTsFile(segment)) {
                hasGap = true;
                break;
            }
            for (String metadata : pending) {
                if (metadata.startsWith("#EXTINF:")) {
                    try { resumeSeconds += Double.parseDouble(metadata.substring(8).split(",", 2)[0]); }
                    catch (NumberFormatException ignored) { }
                }
            }
            retained.addAll(pending);
            retained.add(entry);
            pending.clear();
            segmentCount++;
        }

        if (segmentCount == 0) {
            java.nio.file.Files.deleteIfExists(playlist);
            return new HlsResumePoint(0, nextFileNumber, false);
        }
        java.nio.file.Files.write(playlist, retained, StandardCharsets.UTF_8);
        long startNumber = nextFileNumber;
        if (startNumber < segmentCount) startNumber = segmentCount;
        return new HlsResumePoint(resumeSeconds, startNumber, hasGap || segmentCount > 0);
    }

    private MediaTrackDTO toTrackDTO(FileMediaStream stream) {
        return new MediaTrackDTO(stream.getStreamIndex(), stream.getStreamType(), stream.getCodecName(),
                stream.getLanguage(), stream.getTitle(), Boolean.TRUE.equals(stream.getDefaultTrack()),
                stream.getChannels(), stream.getChannelLayout(), isBitmapSubtitle(stream.getCodecName()));
    }

    private FileMediaInfo probeIfNeeded(Files file, File source) {
        long size = source.length();
        long modified = source.lastModified();
        FileMediaInfo existing = mediaInfoDao.findById(file.getId()).orElse(null);
        if (existing != null && existing.getProbeStatus() != null && existing.getProbeStatus() == 1
                && existing.getSourceSize() == size && existing.getSourceMtimeMs() == modified) {
            return existing;
        }

        return refreshProbe(file, source, size, modified, existing);
    }

    private FileMediaInfo refreshProbe(Files file, File source, long size, long modified, FileMediaInfo existing) {
        FileMediaInfo info = existing == null ? new FileMediaInfo() : existing;
        if (info.getHlsCompleted() == null) info.setHlsCompleted(false);
        info.setFileId(file.getId());
        info.setSourceSize(size);
        info.setSourceMtimeMs(modified);
        info.setProbeStatus(0);
        info.setProbeError(null);
        try {
            Process process = new ProcessBuilder(ffprobePath, "-v", "error", "-show_format", "-show_streams", "-of", "json", source.getAbsolutePath())
                    .redirectErrorStream(true).start();
            String json = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exitCode = process.waitFor();
            if (exitCode != 0) throw new IOException("ffprobe exited with " + exitCode + ": " + json);
            JsonNode root = objectMapper.readTree(json);
            JsonNode format = root.path("format");
            info.setFormatName(text(format, "format_name"));
            info.setDurationMs(secondsToMillis(text(format, "duration")));
            info.setBitRate(longValue(text(format, "bit_rate")));
            info.setRawProbeJson(json);

            List<FileMediaStream> streams = new ArrayList<>();
            Integer primaryVideoIndex = null;
            JsonNode streamNodes = root.path("streams");
            for (JsonNode node : streamNodes) {
                FileMediaStream stream = new FileMediaStream();
                int streamIndex = node.path("index").asInt(-1);
                if (streamIndex < 0) continue;
                stream.setFileId(file.getId());
                stream.setStreamIndex(streamIndex);
                String type = text(node, "codec_type");
                stream.setStreamType(type);
                stream.setCodecName(text(node, "codec_name"));
                stream.setCodecLongName(text(node, "codec_long_name"));
                stream.setProfile(text(node, "profile"));
                stream.setWidth(intValue(node.path("width").asText(null)));
                stream.setHeight(intValue(node.path("height").asText(null)));
                stream.setFrameRate(parseRate(text(node, "avg_frame_rate")));
                stream.setPixelFormat(text(node, "pix_fmt"));
                stream.setSampleRate(intValue(text(node, "sample_rate")));
                stream.setChannels(intValue(text(node, "channels")));
                stream.setChannelLayout(text(node, "channel_layout"));
                stream.setBitRate(longValue(text(node, "bit_rate")));
                stream.setLanguage(text(node.path("tags"), "language"));
                stream.setTitle(text(node.path("tags"), "title"));
                stream.setDefaultTrack(node.path("disposition").path("default").asInt(0) == 1);
                stream.setForced(node.path("disposition").path("forced").asInt(0) == 1);
                stream.setRawStreamJson(objectMapper.writeValueAsString(node));
                streams.add(stream);
                if ("video".equals(type) && primaryVideoIndex == null
                        && node.path("disposition").path("attached_pic").asInt(0) != 1) {
                    primaryVideoIndex = streamIndex;
                }
            }
            if (primaryVideoIndex == null) throw new IllegalArgumentException("文件中没有可播放的视频轨道");
            Integer selectedVideoIndex = primaryVideoIndex;
            FileMediaStream primaryVideo = streams.stream().filter(s -> s.getStreamIndex().equals(selectedVideoIndex)).findFirst().orElseThrow();
            info.setVideoStreamIndex(selectedVideoIndex);
            info.setVideoCodecName(primaryVideo.getCodecName());
            info.setVideoProfile(primaryVideo.getProfile());
            info.setWidth(primaryVideo.getWidth());
            info.setHeight(primaryVideo.getHeight());
            info.setFrameRate(primaryVideo.getFrameRate());
            info.setPixelFormat(primaryVideo.getPixelFormat());
            info.setProbeStatus(1);
            info.setProbeVersion("ffprobe");
            info.setProbedAt(LocalDateTime.now());
            mediaStreamDao.deleteByFileId(file.getId());
            mediaStreamDao.saveAll(streams);
            mediaInfoDao.save(info);
            return info;
        } catch (Exception e) {
            info.setProbeStatus(2);
            info.setProbeError(e.getMessage());
            info.setProbedAt(LocalDateTime.now());
            mediaInfoDao.save(info);
            log.error("ffprobe failed for fileId={}", file.getId(), e);
            throw new IllegalStateException("读取媒体信息失败：" + e.getMessage(), e);
        }
    }

    private void startTranscode(String key, Files file, FileMediaInfo info, int audioIndex, int burnInSubtitleIndex, Path outputDir) {
        synchronized (jobs) {
            if (jobs.containsKey(key)) return;
            cancelledVariants.remove(key);
            try {
                java.nio.file.Files.createDirectories(outputDir);
                FileMediaVariant variant = variantDao.findById(key).orElse(null);
                if (variant == null) return;
                variant.setStatus(STATUS_QUEUED);
                variant.setProgressPercent(BigDecimal.ZERO);
                variant.setErrorMessage(null);
                variantDao.save(variant);
            } catch (Exception e) {
                log.error("Unable to prepare media cache, variant={}", key, e);
                variantDao.findById(key).ifPresent(variant -> {
                    variant.setStatus(STATUS_FAILED);
                    variant.setErrorMessage(e.getMessage());
                    variant.setCompletedAt(LocalDateTime.now());
                    variantDao.save(variant);
                });
                return;
            }
            CompletableFuture<Void> job = CompletableFuture.runAsync(
                    () -> transcode(key, file, info, audioIndex, burnInSubtitleIndex, outputDir), transcodeExecutor);
            jobs.put(key, job);
            job.whenComplete((unused, error) -> {
                jobs.remove(key, job);
                boolean shouldResume = cancelledVariants.remove(key)
                        && sessions.values().stream().anyMatch(session -> session.variantKey().equals(key));
                if (shouldResume) startTranscode(key, file, info, audioIndex, burnInSubtitleIndex, outputDir);
            });
        }
    }

    private void transcode(String key, Files file, FileMediaInfo info, int audioIndex, int burnInSubtitleIndex, Path outputDir) {
        FileMediaVariant variant = variantDao.findById(key).orElse(null);
        if (variant == null) return;
        try {
            HlsResumePoint resumePoint = prepareResume(outputDir);
            variant.setStatus(STATUS_RUNNING);
            variant.setProgressPercent(BigDecimal.ZERO);
            variant.setStartedAt(LocalDateTime.now());
            variant.setErrorMessage(null);
            variantDao.save(variant);
            updateHlsCacheInfo(file.getId(), outputDir, false);

            // Keep conversion close to playback demand instead of racing through the full source.
            List<String> command = new ArrayList<>(List.of(ffmpegPath, "-hide_banner", "-y", "-re"));
            if (resumePoint.resumeSeconds() > 0) {
                command.addAll(List.of("-copyts", "-ss", BigDecimal.valueOf(resumePoint.resumeSeconds()).stripTrailingZeros().toPlainString()));
            }
            command.addAll(List.of("-i", file.getStoragePath()));
            if (burnInSubtitleIndex >= 0) {
                String filter = "[0:" + burnInSubtitleIndex + "]graphicsub2video[subs];[0:" + info.getVideoStreamIndex()
                        + "][subs]overlay=eof_action=pass[vout]";
                command.addAll(List.of("-filter_complex", filter, "-map", "[vout]"));
            } else {
                command.addAll(List.of("-map", "0:" + info.getVideoStreamIndex()));
            }
            if (audioIndex >= 0) {
                command.addAll(List.of("-map", "0:" + audioIndex));
            }
            boolean copyVideo = burnInSubtitleIndex < 0 && "h264".equalsIgnoreCase(info.getVideoCodecName())
                    && "yuv420p".equalsIgnoreCase(info.getPixelFormat());
            FileMediaStream selectedAudio = audioIndex < 0 ? null
                    : mediaStreamDao.findById(new com.xiaobin.home.entity.FileMediaStreamId(file.getId(), audioIndex)).orElse(null);
            boolean copyAudio = selectedAudio != null && "aac".equalsIgnoreCase(selectedAudio.getCodecName())
                    && "lc".equalsIgnoreCase(selectedAudio.getProfile())
                    && selectedAudio.getChannels() != null && selectedAudio.getChannels() <= 2
                    && selectedAudio.getSampleRate() != null && selectedAudio.getSampleRate() >= 44100;
            log.info("Starting HLS generation, fileId={}, videoCodec={}, pixelFormat={}, copyVideo={}, audioCodec={}, audioProfile={}, copyAudio={}",
                    file.getId(), info.getVideoCodecName(), info.getPixelFormat(), copyVideo,
                    selectedAudio == null ? null : selectedAudio.getCodecName(),
                    selectedAudio == null ? null : selectedAudio.getProfile(), copyAudio);
            command.addAll(copyVideo
                    ? List.of("-c:v", "copy")
                    : List.of("-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-crf", "24", "-pix_fmt", "yuv420p",
                        "-force_key_frames", "expr:gte(t,n_forced*3)"));
            if (audioIndex >= 0) {
                if (copyAudio) {
                    command.addAll(List.of("-c:a", "copy"));
                } else {
                    // Normalize AAC profiles and multichannel layouts for browser compatibility.
                    command.addAll(List.of("-c:a", "aac", "-profile:a", "aac_low", "-ar", "48000", "-ac", "2", "-b:a", "160k"));
                }
            }
            command.addAll(List.of("-hls_time", "3", "-hls_list_size", "0", "-start_number", Long.toString(resumePoint.startNumber())));
            if (resumePoint.append()) command.addAll(List.of("-hls_flags", "append_list"));
            command.addAll(List.of("-hls_playlist_type", "event", "-hls_segment_filename",
                    outputDir.resolve("segment_%05d.ts").toString(), "-progress", "pipe:1", "-nostats", "-loglevel", "error",
                    "-f", "hls", outputDir.resolve("index.m3u8").toString()));
            log.info("Starting HLS generation, fileId={}, resumeSeconds={}, existingSegmentNumber={}",
                    file.getId(), resumePoint.resumeSeconds(), resumePoint.startNumber());
            long transcodeStartedAt = System.nanoTime();
            runFfmpegWithProgress(command, info.getDurationMs(), variant);
            log.info("HLS generation completed, fileId={}, elapsedSeconds={}", file.getId(),
                    TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - transcodeStartedAt));
            if (!isCompleteHlsCache(outputDir)) throw new IOException("HLS 输出不完整");

            long cacheBytes;
            try (var paths = java.nio.file.Files.walk(outputDir)) {
                cacheBytes = paths.filter(java.nio.file.Files::isRegularFile).mapToLong(path -> {
                    try { return java.nio.file.Files.size(path); } catch (IOException ignored) { return 0L; }
                }).sum();
            }
            variant.setStatus(STATUS_READY);
            variant.setProgressPercent(BigDecimal.valueOf(100));
            variant.setManifestPath("index.m3u8");
            variant.setCacheBytes(cacheBytes);
            variant.setCompletedAt(LocalDateTime.now());
            variantDao.save(variant);
            updateHlsCacheInfo(file.getId(), outputDir, true);
        } catch (Exception e) {
            if (cancelledVariants.contains(key)) {
                log.info("Stopped HLS generation after last session closed, fileId={}, variant={}", file.getId(), key);
                variant.setStatus(STATUS_QUEUED);
                variant.setErrorMessage(null);
                variantDao.save(variant);
                updateHlsCacheInfo(file.getId(), outputDir, false);
                return;
            }
            log.error("ffmpeg transcode failed for fileId={}, variant={}", file.getId(), key, e);
            variant.setStatus(STATUS_FAILED);
            variant.setErrorMessage(e.getMessage());
            variant.setCompletedAt(LocalDateTime.now());
            variantDao.save(variant);
            updateHlsCacheInfo(file.getId(), outputDir, false);
        }
    }

    private void runFfmpegWithProgress(List<String> command, Long durationMs, FileMediaVariant variant) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ffmpegProcesses.put(variant.getVariantKey(), process);
        if (cancelledVariants.contains(variant.getVariantKey())) process.destroy();
        BigDecimal lastSavedProgress = BigDecimal.valueOf(-1);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("out_time_ms=") && durationMs != null && durationMs > 0) {
                    long micros = longValue(line.substring("out_time_ms=".length()), 0L);
                    BigDecimal progress = BigDecimal.valueOf(micros)
                            .divide(BigDecimal.valueOf(durationMs * 10L), 4, java.math.RoundingMode.HALF_UP)
                            .min(BigDecimal.valueOf(99));
                    if (progress.subtract(lastSavedProgress).abs().compareTo(BigDecimal.ONE) >= 0) {
                        variant.setProgressPercent(progress);
                        variantDao.save(variant);
                        lastSavedProgress = progress;
                    }
                }
                if (line.startsWith("Error")) log.warn("ffmpeg: {}", line);
            }
        }
        try {
            int exit = process.waitFor();
            if (exit != 0) throw new IOException("ffmpeg exited with " + exit);
        } finally {
            ffmpegProcesses.remove(variant.getVariantKey(), process);
        }
    }

    private void runCommand(List<String> command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        if (exit != 0) throw new IOException("FFmpeg subtitle conversion failed: " + output);
    }

    private Path cacheDirectory(Long fileId, String variantKey) {
        String basePath;
        if (isMemoryCacheMode()) {
            basePath = memoryCacheRoot.toString();
        } else if ("disk".equalsIgnoreCase(hlsCacheMode)) {
            basePath = ftpConfig.getMediaPlayPath();
        } else {
            throw new IllegalStateException("media.hls-cache-mode 仅支持 memory 或 disk");
        }
        if (basePath == null || basePath.isBlank()) {
            throw new IllegalStateException("ftp.media-play-path 未配置");
        }
        return Path.of(basePath, String.valueOf(fileId), variantKey).toAbsolutePath().normalize();
    }

    private boolean isMemoryCacheMode() {
        return "memory".equalsIgnoreCase(hlsCacheMode);
    }

    private void updateHlsCacheInfo(Long fileId, Path path, boolean completed) {
        mediaInfoDao.findById(fileId).ifPresent(info -> {
            info.setHlsPath(path.toAbsolutePath().normalize().toString());
            info.setHlsCompleted(completed);
            mediaInfoDao.save(info);
        });
    }

    private boolean isCompleteTsFile(Path path) throws IOException {
        if (!java.nio.file.Files.isRegularFile(path)) return false;
        long size = java.nio.file.Files.size(path);
        if (size < 188 || size % 188 != 0) return false;
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(0);
            if (file.readUnsignedByte() != 0x47) return false;
            file.seek(size - 188);
            return file.readUnsignedByte() == 0x47;
        }
    }

    private void deleteCacheDirectory(Path outputDir) throws IOException {
        if (!java.nio.file.Files.exists(outputDir)) return;
        try (var paths = java.nio.file.Files.walk(outputDir)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                java.nio.file.Files.deleteIfExists(path);
            }
        }
    }

    private PlaybackSession requireSession(String sessionId) {
        PlaybackSession session = sessions.get(sessionId);
        if (session == null || session.createdAt().isBefore(LocalDateTime.now().minusHours(12))) {
            sessions.remove(sessionId);
            throw new IllegalArgumentException("播放会话不存在或已过期");
        }
        return session;
    }

    private void purgeExpiredSessions() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(12);
        sessions.entrySet().removeIf(entry -> entry.getValue().createdAt().isBefore(cutoff));
    }

    private boolean isBitmapSubtitle(String codec) {
        return codec != null && (codec.contains("pgs") || codec.contains("dvd_subtitle") || codec.contains("dvb_subtitle") || codec.contains("xsub"));
    }

    private boolean isSelectableSubtitle(String codec) {
        return isSupportedTextSubtitle(codec) || isBitmapSubtitle(codec);
    }

    private boolean isSupportedTextSubtitle(String codec) {
        if (codec == null || isBitmapSubtitle(codec)) return false;
        return List.of("subrip", "ass", "ssa", "mov_text", "webvtt", "text").contains(codec.toLowerCase());
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private Long secondsToMillis(String value) {
        if (value == null) return null;
        try { return new BigDecimal(value).multiply(BigDecimal.valueOf(1000)).longValue(); }
        catch (NumberFormatException e) { return null; }
    }

    private Integer intValue(String value) {
        try { return value == null ? null : Integer.valueOf(value); }
        catch (NumberFormatException e) { return null; }
    }

    private Long longValue(String value) { return longValue(value, null); }
    private Long longValue(String value, Long fallback) {
        try { return value == null ? fallback : Long.valueOf(value); }
        catch (NumberFormatException e) { return fallback; }
    }

    private BigDecimal parseRate(String value) {
        if (value == null || value.equals("0/0")) return null;
        try {
            String[] parts = value.split("/");
            BigDecimal numerator = new BigDecimal(parts[0]);
            BigDecimal denominator = parts.length > 1 ? new BigDecimal(parts[1]) : BigDecimal.ONE;
            return denominator.signum() == 0 ? null : numerator.divide(denominator, 4, java.math.RoundingMode.HALF_UP);
        } catch (Exception e) { return null; }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("Unable to create media cache key", e); }
    }

    @PreDestroy
    public void shutdown() {
        ffmpegProcesses.values().forEach(Process::destroyForcibly);
        transcodeExecutor.shutdownNow();
        subtitleExecutor.shutdownNow();
    }

    private record PlaybackSession(String variantKey, Long fileId, Integer userId, LocalDateTime createdAt, Long durationMs,
                                   Integer selectedAudioStreamIndex, Integer selectedSubtitleStreamIndex, Long resumePositionMs) {}

    private record HlsResumePoint(double resumeSeconds, long startNumber, boolean append) {}
}
