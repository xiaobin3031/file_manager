package com.xiaobin.home.controller;

import com.xiaobin.home.dto.ApiResponse;
import com.xiaobin.home.dto.FileTokenContext;
import com.xiaobin.home.dto.FtpDirsDTO;
import com.xiaobin.home.dto.login.UserFtpCache;
import com.xiaobin.home.entity.Files;
import com.xiaobin.home.entity.PlayHistory;
import com.xiaobin.home.repository.FilesDao;
import com.xiaobin.home.service.FileService;
import com.xiaobin.home.service.LoginService;
import com.xiaobin.home.service.PlayHistoryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/media")
@Slf4j
public class MediaStreamController {

    private static final int STREAM_BUFFER_SIZE = 64 * 1024;
    private static final long HISTORY_UPDATE_INTERVAL_MILLIS = 10_000;
    private final Map<String, Long> lastHistoryUpdate = new ConcurrentHashMap<>();

    @Autowired
    private LoginService loginService;
    @Autowired
    private FilesDao filesDao;
    @Autowired
    private PlayHistoryService playHistoryService;
    @Autowired
    private FileService fileService;

    @GetMapping("/play")
    public void streamMedia(
            @RequestParam("fileId") Long fileId,
            @RequestParam("token") String token,
            HttpServletRequest request, HttpServletResponse response) {
        FileTokenContext tokenContext = this.fileService.readFileTokenContext(token);
        if (tokenContext == null || tokenContext.userId() == null || tokenContext.foldId() == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        int loginId = tokenContext.userId();
        com.xiaobin.home.entity.Files files = this.filesDao.loadFileInFold(tokenContext.foldId(), fileId, loginId);
        if (files == null) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        File mediaFile = new File(files.getStoragePath());
        if (!mediaFile.exists()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }

        long fileLength = mediaFile.length();
        response.setHeader("Accept-Ranges", "bytes");
        response.setContentType(files.getFileType() == null ? "application/octet-stream" : files.getFileType());

        if (fileLength == 0) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentLengthLong(0);
            return;
        }

        String range = request.getHeader("Range");
        long start = 0, end = fileLength - 1;
        boolean partial = false;

        if (range != null && range.startsWith("bytes=")) {
            String rangeValue = range.substring("bytes=".length()).trim();
            // This endpoint supports one byte range. Multiple ranges need multipart/byteranges.
            if (rangeValue.contains(",")) {
                sendRangeNotSatisfiable(response, fileLength);
                return;
            }
            String[] ranges = rangeValue.split("-", -1);
            try {
                if (ranges.length != 2) {
                    sendRangeNotSatisfiable(response, fileLength);
                    return;
                }
                if (ranges[0].isEmpty()) {
                    long suffixLength = Long.parseLong(ranges[1]);
                    if (suffixLength <= 0) {
                        sendRangeNotSatisfiable(response, fileLength);
                        return;
                    }
                    start = Math.max(0, fileLength - suffixLength);
                } else {
                    start = Long.parseLong(ranges[0]);
                }
                if (!ranges[0].isEmpty() && !ranges[1].isEmpty()) {
                    end = Long.parseLong(ranges[1]);
                }
                if (start >= fileLength || end < start) {
                    sendRangeNotSatisfiable(response, fileLength);
                    return;
                }
                end = Math.min(end, fileLength - 1);
                partial = true;
            } catch (NumberFormatException e) {
                sendRangeNotSatisfiable(response, fileLength);
                return;
            }
        }

        long contentLength = end - start + 1;
        response.setContentLengthLong(contentLength);
        if (partial) {
            response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
            response.setHeader("Content-Range", "bytes " + start + "-" + end + "/" + fileLength);
        }

        boolean transferCompleted = false;
        try (RandomAccessFile raf = new RandomAccessFile(mediaFile, "r");
             OutputStream os = response.getOutputStream()) {

            raf.seek(start);
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            long remaining = contentLength;
            int len;

            while ((len = raf.read(buffer, 0, (int) Math.min(buffer.length, remaining))) > 0) {
                os.write(buffer, 0, len);
                remaining -= len;
                if (remaining <= 0) break;
            }
            os.flush();
            transferCompleted = remaining == 0;
        } catch (IOException e) {
            // A seek commonly aborts the previous response; do not write history for it.
            log.debug("视频流传输中断: {}", e.getMessage());
        }

        if (!transferCompleted) return;

        String historyKey = loginId + ":" + tokenContext.foldId();
        long now = System.currentTimeMillis();
        AtomicBoolean shouldUpdateHistory = new AtomicBoolean();
        lastHistoryUpdate.compute(historyKey, (key, lastUpdate) -> {
            if (lastUpdate == null || now - lastUpdate >= HISTORY_UPDATE_INTERVAL_MILLIS) {
                shouldUpdateHistory.set(true);
                return now;
            }
            return lastUpdate;
        });
        if (!shouldUpdateHistory.get()) return;

        PlayHistory history = new PlayHistory();
        history.setFoldId(files.getFoldId());
        history.setFileType(files.getFileType());
        history.setUserId(files.getUserId());
        history.setFoldPath(tokenContext.foldIds().stream().map(String::valueOf).collect(Collectors.joining(",")));
        history.setUpdateTime(LocalDateTime.now());
        history.setFileId(files.getId());
        history.setStart(start);
        history.setEnd(end);
        try {
            this.playHistoryService.replaceHistory(history);
        } catch (RuntimeException e) {
            // History persistence must not turn a successful media response into a playback error.
            lastHistoryUpdate.remove(historyKey, now);
            log.warn("更新视频播放记录失败, fileId: {}", files.getId(), e);
        }
    }

    private void sendRangeNotSatisfiable(HttpServletResponse response, long fileLength) {
        response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
        response.setHeader("Content-Range", "bytes */" + fileLength);
    }

    @PostMapping("/next")
    public ApiResponse nextVideoId(@RequestBody Files reqFiles) {
        Files files = null;
        if (reqFiles.getId() != null) {
            UserFtpCache ftpCache = loginService.getFtpCache();
            Integer userId = this.loginService.getLoginId();
            Files curFiles = this.filesDao.loadById(reqFiles.getId(), userId);
            if (curFiles == null) {
                return ApiResponse.ok();
            }
            if (curFiles.getSort() != null) {
                files = this.filesDao.loadNextFileInFold(curFiles.getFoldId(), curFiles.getSort(), userId, curFiles.getFileType());
            } else {
                files = this.filesDao.loadNextFileInFold(curFiles.getFoldId(), curFiles.getId(), userId, curFiles.getFileType());
            }
        }
        return ApiResponse.ok(files);
    }

    @PostMapping("/previous")
    public ApiResponse previousVideoId(@RequestBody Files reqFiles) {
        Files files = null;
        if (reqFiles.getId() != null) {
            Integer userId = this.loginService.getLoginId();
            Files curFiles = this.filesDao.loadById(reqFiles.getId(), userId);
            if (curFiles == null) {
                return ApiResponse.ok();
            }
            if (curFiles.getSort() != null) {
                files = this.filesDao.loadPrevFileInFold(curFiles.getFoldId(), curFiles.getSort(), userId, curFiles.getFileType());
            } else {
                files = this.filesDao.loadPrevFileInFold(curFiles.getFoldId(), curFiles.getId(), userId, curFiles.getFileType());
            }
            log.info("files is null: {}, next files: {}", files == null, files == null ? 0L : files.getId());
        }
        return ApiResponse.ok(files);
    }

    @PostMapping("video-list")
    public ApiResponse videoList(@RequestBody Files reqFiles) {
        List<FtpDirsDTO> list = new ArrayList<>();
        if (reqFiles.getId() != null) {
            Integer userId = this.loginService.getLoginId();
            Files curFiles = this.filesDao.loadById(reqFiles.getId(), userId);
            if (curFiles == null) {
                return ApiResponse.ok();
            }
            List<Files> files = this.filesDao.findByFileTypeAndFoldIdAndDeletedFalse(curFiles.getFileType(), curFiles.getFoldId());
            this.fileService.formatFiles(files, list);
        }
        return ApiResponse.ok(list);
    }
}
