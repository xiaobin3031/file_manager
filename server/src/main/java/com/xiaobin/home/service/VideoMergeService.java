package com.xiaobin.home.service;

import com.xiaobin.home.entity.Files;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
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

    @Value("${media.ffmpeg-path:ffmpeg}")
    private String ffmpegPath;
    @Value("${media.ffprobe-path:ffprobe}")
    private String ffprobePath;

    public VideoMergeService(FileService fileService) {
        this.fileService = fileService;
    }

    public void submit(List<Files> sources, Long targetFoldId, Integer userId, String outputName) {
        List<String> sourcePaths = sources.stream().map(Files::getStoragePath).toList();
        mergeExecutor.submit(() -> merge(sourcePaths, targetFoldId, userId, outputName));
    }

    private void merge(List<String> sourcePaths, Long targetFoldId, Integer userId, String outputName) {
        Path targetDirectory = Path.of(fileService.getRootPath(), String.valueOf(targetFoldId));
        Path output = targetDirectory.resolve(outputName);
        Path listFile = targetDirectory.resolve(".merge-list-" + UUID.randomUUID() + ".txt");
        try {
            List<String> concatEntries = new ArrayList<>();
            for (String sourcePath : sourcePaths) {
                String absolutePath = Path.of(sourcePath).toAbsolutePath().normalize().toString();
                concatEntries.add("file '" + escapeConcatPath(absolutePath) + "'");
                BigDecimal duration = probeDuration(absolutePath);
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
            log.info("Merged {} videos into {}", sourcePaths.size(), output);
        } catch (Exception error) {
            log.error("Video merge failed for output {}", output, error);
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

    private BigDecimal probeDuration(String sourcePath) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(ffprobePath, "-v", "error", "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1", sourcePath)
                .redirectErrorStream(true)
                .start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            output = reader.lines().findFirst().orElse("").trim();
        }
        int exitCode = process.waitFor();
        if (exitCode != 0 || output.isBlank() || "N/A".equalsIgnoreCase(output)) {
            throw new IOException("Unable to read media duration with ffprobe: " + sourcePath);
        }
        try {
            BigDecimal duration = new BigDecimal(output);
            if (duration.signum() <= 0) throw new NumberFormatException("non-positive duration");
            return duration;
        } catch (NumberFormatException e) {
            throw new IOException("Invalid media duration from ffprobe for " + sourcePath + ": " + output, e);
        }
    }

    @PreDestroy
    public void shutdown() {
        mergeExecutor.shutdownNow();
    }
}
