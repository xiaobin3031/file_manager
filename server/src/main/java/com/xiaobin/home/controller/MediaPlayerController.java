package com.xiaobin.home.controller;

import com.xiaobin.home.dto.ApiResponse;
import com.xiaobin.home.dto.media.MediaSessionDTO;
import com.xiaobin.home.dto.media.MediaSessionRequest;
import com.xiaobin.home.dto.media.MediaPlaybackProgressRequest;
import com.xiaobin.home.dto.login.LoginUser;
import com.xiaobin.home.service.LoginService;
import com.xiaobin.home.service.MediaPlaybackService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/media-player")
public class MediaPlayerController {
    private final LoginService loginService;
    private final MediaPlaybackService playbackService;

    public MediaPlayerController(LoginService loginService, MediaPlaybackService playbackService) {
        this.loginService = loginService;
        this.playbackService = playbackService;
    }

    @PostMapping("/sessions")
    public ApiResponse createSession(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                     @RequestBody MediaSessionRequest request) {
        LoginUser user = loginService.getLoginUser(extractToken(authorization));
        return ApiResponse.ok(playbackService.createSession(request, user.getId()));
    }

    @GetMapping("/sessions/{sessionId}")
    public ApiResponse getSession(@PathVariable String sessionId) {
        return ApiResponse.ok(playbackService.getSession(sessionId));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ApiResponse closeSession(@PathVariable String sessionId) {
        playbackService.closeSession(sessionId);
        return ApiResponse.ok();
    }

    @PostMapping("/sessions/{sessionId}/close")
    public ApiResponse saveProgressAndCloseSession(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                                   @PathVariable String sessionId,
                                                   @RequestBody MediaPlaybackProgressRequest request) {
        LoginUser user = loginService.getLoginUser(extractToken(authorization));
        playbackService.savePlaybackProgress(sessionId, user.getId(), request);
        playbackService.closeSession(sessionId);
        return ApiResponse.ok();
    }

    @PutMapping("/sessions/{sessionId}/history")
    public ApiResponse savePlaybackProgress(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                            @PathVariable String sessionId,
                                            @RequestBody MediaPlaybackProgressRequest request) {
        LoginUser user = loginService.getLoginUser(extractToken(authorization));
        playbackService.savePlaybackProgress(sessionId, user.getId(), request);
        return ApiResponse.ok();
    }

    @GetMapping("/sessions/{sessionId}/hls/{filename:.+}")
    public ResponseEntity<Resource> getHlsFile(@PathVariable String sessionId, @PathVariable String filename) throws IOException {
        Path path = playbackService.getHlsFile(sessionId, filename);
        if (path == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, "1")
                    .build();
        }
        boolean playlist = filename.endsWith(".m3u8");
        MediaType contentType = playlist
                ? MediaType.parseMediaType("application/vnd.apple.mpegurl")
                : MediaType.parseMediaType("video/mp2t");
        CacheControl cacheControl = playlist ? CacheControl.noStore() : CacheControl.maxAge(1, TimeUnit.HOURS).cachePrivate();
        return fileResponse(path, contentType, cacheControl);
    }

    @GetMapping("/sessions/{sessionId}/subtitles/{streamIndex}.vtt")
    public ResponseEntity<Resource> getSubtitle(@PathVariable String sessionId, @PathVariable Integer streamIndex) throws IOException {
        Path path = playbackService.getSubtitleFile(sessionId, streamIndex);
        return fileResponse(path, MediaType.parseMediaType("text/vtt; charset=UTF-8"),
                CacheControl.maxAge(1, TimeUnit.HOURS).cachePrivate());
    }

    private ResponseEntity<Resource> fileResponse(Path path, MediaType contentType, CacheControl cacheControl) throws IOException {
        return ResponseEntity.ok()
                .contentType(contentType)
                .contentLength(Files.size(path))
                .cacheControl(cacheControl)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .body(new FileSystemResource(path));
    }

    private String extractToken(String authorization) {
        if (authorization == null || authorization.isBlank()) throw new IllegalArgumentException("not login");
        return authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : authorization.trim();
    }
}
