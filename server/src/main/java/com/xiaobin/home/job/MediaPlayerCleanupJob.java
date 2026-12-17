package com.xiaobin.home.job;

import com.xiaobin.home.service.MediaPlaybackService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class MediaPlayerCleanupJob {
    private final MediaPlaybackService playbackService;

    public MediaPlayerCleanupJob(MediaPlaybackService playbackService) {
        this.playbackService = playbackService;
    }

    @Scheduled(cron = "0 20 4 * * ?")
    public void cleanupExpiredVariants() {
        log.info("开始清理过期媒体转码缓存");
        playbackService.cleanupExpiredVariants();
        log.info("过期媒体转码缓存清理完成");
    }

    @Scheduled(fixedDelay = 1000)
    public void stopInactivePlaybackSessions() {
        playbackService.stopInactivePlaybackSessions();
    }
}
