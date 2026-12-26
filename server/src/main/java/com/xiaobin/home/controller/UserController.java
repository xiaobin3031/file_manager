package com.xiaobin.home.controller;

import com.xiaobin.home.dto.ApiResponse;
import com.xiaobin.home.dto.LogsLoadDTO;
import com.xiaobin.home.entity.Logs;
import com.xiaobin.home.repository.LogsDao;
import com.xiaobin.home.service.LoginService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.List;

@RestController
@RequestMapping("/user")
public class UserController {

    @Autowired
    private LogsDao logsDao;
    @Autowired
    private LoginService loginService;

    @GetMapping
    public ApiResponse readLog(@RequestParam("logId") Long logId) {
        Logs log = this.logsDao.findOneByIdAndUserId(logId, this.loginService.getLoginId());
        if(log != null) {
            log.setRead(true);
            this.logsDao.save(log);
        }
        return ApiResponse.ok();
    }

    @GetMapping("/unreadLogCount")
    public ApiResponse unreadLogCount() {
        long l = this.logsDao.countByUserIdAndRead(this.loginService.getLoginId(), false);
        return ApiResponse.ok(l);
    }

    @GetMapping("/loadLogs")
    public ApiResponse loadLogs(LogsLoadDTO dto) {
        int pageNumber = Math.max(0, dto.getPage() - 1);
        int pageSize = Math.max(1, Math.min(dto.getLimit(), 100));
        Page<Logs> page = this.logsDao.findAllByUserId(this.loginService.getLoginId(),
                PageRequest.of(pageNumber, pageSize, Sort.by(Sort.Direction.DESC, "id")));
        return ApiResponse.ok(Map.of("total", page.getTotalElements(), "items", page.getContent()));
    }

    @PostMapping("/logs/delete")
    public ApiResponse deleteLogs(@RequestBody List<Long> ids) {
        if (ids == null || ids.isEmpty()) return ApiResponse.error("请选择要删除的日志");
        this.logsDao.deleteOwnedLogs(ids, this.loginService.getLoginId());
        return ApiResponse.ok();
    }

    @PostMapping("/logs/clean")
    public ApiResponse cleanLogs() {
        this.logsDao.deleteAllByUserId(this.loginService.getLoginId());
        return ApiResponse.ok();
    }
}
