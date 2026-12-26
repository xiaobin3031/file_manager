package com.xiaobin.home.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiaobin.home.entity.FileMediaInfo;
import com.xiaobin.home.entity.FileMediaStream;
import com.xiaobin.home.entity.Files;
import com.xiaobin.home.repository.FileMediaInfoDao;
import com.xiaobin.home.repository.FileMediaStreamDao;
import com.xiaobin.home.repository.LogsDao;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.RoundingMode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
@Slf4j
public class VideoMergeService {
    private final ExecutorService mergeExecutor = Executors.newFixedThreadPool(2);
    private final FileService fileService;
    private final LogsDao logsDao;
    private final FileMediaInfoDao mediaInfoDao;
    private final FileMediaStreamDao mediaStreamDao;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${media.ffmpeg-path:ffmpeg}")
    private String ffmpegPath;
    @Value("${media.ffprobe-path:ffprobe}")
    private String ffprobePath;

    public VideoMergeService(FileService fileService, LogsDao logsDao,
                             FileMediaInfoDao mediaInfoDao, FileMediaStreamDao mediaStreamDao) {
        this.fileService = fileService;
        this.logsDao = logsDao;
        this.mediaInfoDao = mediaInfoDao;
        this.mediaStreamDao = mediaStreamDao;
    }

    public void submit(List<Files> sources, Long targetFoldId, Integer userId, String outputName) {
        mergeExecutor.submit(() -> merge(sources, targetFoldId, userId, outputName));
    }

    private void merge(List<Files> sources, Long targetFoldId, Integer userId, String outputName) {
        List<String> sourcePaths = sources.stream().map(Files::getStoragePath).toList();
        Path targetDirectory = Path.of(fileService.getRootPath(), String.valueOf(targetFoldId));
        Path output = targetDirectory.resolve(outputName);
        Path listFile = targetDirectory.resolve(".merge-list-" + UUID.randomUUID() + ".txt");
        try {
            List<FileMediaInfo> mediaInfos = ensureCompatibleSources(sources);
            List<String> concatEntries = new ArrayList<>();
            for (int i = 0; i < sourcePaths.size(); i++) {
                String sourcePath = sourcePaths.get(i);
                String absolutePath = Path.of(sourcePath).toAbsolutePath().normalize().toString();
                concatEntries.add("file '" + escapeConcatPath(absolutePath) + "'");
                Long durationMs = mediaInfos.get(i).getDurationMs();
                if (durationMs == null || durationMs <= 0) {
                    throw new IOException("媒体信息缺少有效时长：" + absolutePath);
                }
                BigDecimal duration = BigDecimal.valueOf(durationMs).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
                concatEntries.add("duration " + duration.toPlainString());
            }
            java.nio.file.Files.write(listFile, concatEntries, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

            List<String> command = new ArrayList<>(List.of(ffmpegPath, "-hide_banner", "-y", "-fflags", "+genpts",
                    "-f", "concat", "-safe", "0", "-i", listFile.toString(),
                    "-map", "0:v:0", "-map", "0:a:0?", "-c", "copy", "-copytb", "1",
                    "-avoid_negative_ts", "make_zero"));
            String lowerName = outputName.toLowerCase(Locale.ROOT);
            if (lowerName.endsWith(".mp4") || lowerName.endsWith(".m4v") || lowerName.endsWith(".mov")
                    || lowerName.endsWith(".3gp")) {
                command.addAll(List.of("-movflags", "+faststart"));
            }
            command.addAll(List.of("-loglevel", "warning", output.toString()));
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();
            StringBuilder logOutput = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (logOutput.length() > 6000) logOutput.delete(0, logOutput.length() - 3000);
                    logOutput.append(line).append('\n');
                }
            }
            int exitCode = process.waitFor();
            if (exitCode != 0 || !java.nio.file.Files.isRegularFile(output) || java.nio.file.Files.size(output) == 0) {
                java.nio.file.Files.deleteIfExists(output);
                throw new IOException("ffmpeg exited with " + exitCode + ": " + logOutput);
            }
            fileService.addFile(targetFoldId, output.toFile(), userId);
            writeMergeLog("视频合并成功", outputName, userId);
            log.info("Merged {} videos into {}", sourcePaths.size(), output);
        } catch (Exception error) {
            log.error("Video merge failed for output {}", output, error);
            writeMergeLog("视频合并失败", outputName + "：" + error.getMessage(), userId);
            try {
                java.nio.file.Files.deleteIfExists(output);
            } catch (IOException cleanupError) {
                log.warn("Unable to remove incomplete merged file {}", output, cleanupError);
            }
        } finally {
            try {
                java.nio.file.Files.deleteIfExists(listFile);
            } catch (IOException cleanupError) {
                log.warn("Unable to remove concat list {}", listFile, cleanupError);
            }
        }
    }

    private String escapeConcatPath(String path) {
        return path.replace("\\", "\\\\").replace("'", "\\'");
    }

    private void writeMergeLog(String title, String content, Integer userId) {
        try {
            logsDao.addLog(title, content, userId);
        } catch (Exception logError) {
            log.error("Unable to write video merge log: {}", title, logError);
        }
    }

    private List<FileMediaInfo> ensureCompatibleSources(List<Files> sources) throws IOException, InterruptedException {
        List<FileMediaInfo> mediaInfos = new ArrayList<>();
        List<String> streamSignatures = new ArrayList<>();
        String referencePath = null;
        for (Files source : sources) {
            String sourcePath = source.getStoragePath();
            String absolutePath = Path.of(sourcePath).toAbsolutePath().normalize().toString();
            File file = new File(absolutePath);
            if (!file.isFile() || !file.canRead()) {
                throw new IOException("视频文件不存在或不可读：" + absolutePath);
            }
            FileMediaInfo info = loadOrProbe(source, file);
            JsonNode streams;
            try {
                streams = objectMapper.readTree(info.getRawProbeJson()).path("streams");
            } catch (Exception e) {
                throw new IOException("解析已缓存的媒体信息失败：" + absolutePath, e);
            }
            String signature = streamSignature(streams, absolutePath);
            if (!streamSignatures.isEmpty() && !streamSignatures.getFirst().equals(signature)) {
                throw new IOException("视频流参数或码率不兼容，已取消合并。基准文件=" + referencePath
                        + "，参数=" + streamSignatures.getFirst() + "；当前文件=" + absolutePath + "，参数=" + signature);
            }
            streamSignatures.add(signature);
            if (referencePath == null) referencePath = absolutePath;
            mediaInfos.add(info);
        }
        return mediaInfos;
    }

    private FileMediaInfo loadOrProbe(Files source, File file) throws IOException, InterruptedException {
        long size = file.length();
        long modified = file.lastModified();
        FileMediaInfo existing = mediaInfoDao.findById(source.getId()).orElse(null);
        if (existing != null && Integer.valueOf(1).equals(existing.getProbeStatus())
                && existing.getSourceSize() != null && existing.getSourceSize() == size
                && existing.getSourceMtimeMs() != null && existing.getSourceMtimeMs() == modified
                && existing.getRawProbeJson() != null && !existing.getRawProbeJson().isBlank()) {
            return existing;
        }

        Process process = new ProcessBuilder(ffprobePath, "-v", "error", "-show_format", "-show_streams", "-of", "json", file.getAbsolutePath())
                .redirectErrorStream(true)
                .start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            output = reader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IOException("ffprobe读取流信息失败：" + file.getAbsolutePath() + "，" + output);
        }
        FileMediaInfo info = existing == null ? new FileMediaInfo() : existing;
        try {
            JsonNode root = objectMapper.readTree(output);
            JsonNode streams = root.path("streams");
            if (!streams.isArray() || streams.isEmpty()) {
                throw new IOException("文件没有可合并的视频流：" + file.getAbsolutePath());
            }
            JsonNode format = root.path("format");
            JsonNode primaryVideo = null;
            for (JsonNode stream : streams) {
                if ("video".equals(text(stream, "codec_type"))
                        && stream.path("disposition").path("attached_pic").asInt(0) != 1) {
                    primaryVideo = stream;
                    break;
                }
            }
            if (primaryVideo == null) {
                throw new IOException("文件没有可合并的视频轨道：" + file.getAbsolutePath());
            }
            info.setFileId(source.getId());
            info.setFormatName(text(format, "format_name"));
            info.setDurationMs(toLong(text(format, "duration"), true));
            info.setBitRate(toLong(text(format, "bit_rate"), false));
            info.setVideoStreamIndex(primaryVideo.path("index").asInt());
            info.setVideoCodecName(text(primaryVideo, "codec_name"));
            info.setVideoProfile(text(primaryVideo, "profile"));
            info.setWidth(integer(text(primaryVideo, "width")));
            info.setHeight(integer(text(primaryVideo, "height")));
            info.setFrameRate(frameRate(text(primaryVideo, "avg_frame_rate")));
            info.setPixelFormat(text(primaryVideo, "pix_fmt"));
            info.setSourceSize(size);
            info.setSourceMtimeMs(modified);
            info.setProbeStatus(1);
            info.setProbeError(null);
            info.setProbeVersion("ffprobe");
            info.setProbedAt(java.time.LocalDateTime.now());
            info.setRawProbeJson(output);
            saveStreamEntities(source.getId(), streams);
            return mediaInfoDao.save(info);
        } catch (IOException e) {
            throw new IOException("解析ffprobe流信息失败：" + file.getAbsolutePath(), e);
        }
    }

    private void saveStreamEntities(Long fileId, JsonNode streamNodes) {
        List<FileMediaStream> streams = new ArrayList<>();
        for (JsonNode node : streamNodes) {
            int index = node.path("index").asInt(-1);
            if (index < 0) continue;
            FileMediaStream stream = new FileMediaStream();
            stream.setFileId(fileId);
            stream.setStreamIndex(index);
            String streamType = text(node, "codec_type");
            if (streamType == null) continue;
            stream.setStreamType(streamType);
            stream.setCodecName(text(node, "codec_name"));
            stream.setCodecLongName(text(node, "codec_long_name"));
            stream.setProfile(text(node, "profile"));
            stream.setWidth(integer(text(node, "width")));
            stream.setHeight(integer(text(node, "height")));
            stream.setPixelFormat(text(node, "pix_fmt"));
            stream.setSampleRate(integer(text(node, "sample_rate")));
            stream.setChannels(integer(text(node, "channels")));
            stream.setChannelLayout(text(node, "channel_layout"));
            stream.setBitRate(toLong(text(node, "bit_rate"), false));
            stream.setLanguage(text(node.path("tags"), "language"));
            stream.setTitle(text(node.path("tags"), "title"));
            stream.setDefaultTrack(node.path("disposition").path("default").asInt(0) == 1);
            stream.setForced(node.path("disposition").path("forced").asInt(0) == 1);
            try {
                stream.setRawStreamJson(objectMapper.writeValueAsString(node));
            } catch (IOException e) {
                throw new IllegalStateException("序列化媒体流信息失败", e);
            }
            streams.add(stream);
        }
        mediaStreamDao.deleteByFileId(fileId);
        mediaStreamDao.saveAll(streams);
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private Integer integer(String value) {
        if (value == null || value.isBlank() || "N/A".equalsIgnoreCase(value)) return null;
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private BigDecimal frameRate(String value) {
        if (value == null || value.isBlank() || "0/0".equals(value)) return null;
        try {
            String[] parts = value.split("/");
            if (parts.length == 2) {
                return new BigDecimal(parts[0]).divide(new BigDecimal(parts[1]), 6, RoundingMode.HALF_UP);
            }
            return new BigDecimal(value);
        } catch (ArithmeticException | NumberFormatException ignored) {
            return null;
        }
    }

    private Long toLong(String value, boolean seconds) {
        if (value == null || value.isBlank() || "N/A".equalsIgnoreCase(value)) return null;
        try {
            BigDecimal number = new BigDecimal(value);
            if (seconds) return number.multiply(BigDecimal.valueOf(1000)).longValue();
            return number.longValue();
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private String streamSignature(JsonNode streams, String sourcePath) throws IOException {
        List<String> signatures = new ArrayList<>();
        for (JsonNode stream : streams) {
            String type = stream.path("codec_type").asText();
            if (!"video".equals(type) && !"audio".equals(type)) continue;
            List<String> fields = new ArrayList<>();
            fields.add(type);
            fields.add(stream.path("codec_name").asText(""));
            fields.add(stream.path("profile").asText(""));
            if ("video".equals(type)) {
                fields.add(stream.path("width").asText(""));
                fields.add(stream.path("height").asText(""));
                fields.add(stream.path("pix_fmt").asText(""));
                fields.add(stream.path("level").asText(""));
                fields.add(stream.path("time_base").asText(""));
            } else {
                fields.add(stream.path("sample_rate").asText(""));
                fields.add(stream.path("channels").asText(""));
                fields.add(stream.path("channel_layout").asText(""));
                fields.add(stream.path("sample_fmt").asText(""));
                fields.add(stream.path("time_base").asText(""));
            }
            signatures.add(String.join("|", fields));
        }
        if (signatures.isEmpty()) {
            throw new IOException("文件没有可合并的音视频流：" + sourcePath);
        }
        return String.join(";", signatures);
    }

    @PreDestroy
    public void shutdown() {
        mergeExecutor.shutdownNow();
    }
}
