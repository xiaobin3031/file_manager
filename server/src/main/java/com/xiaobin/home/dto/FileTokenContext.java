package com.xiaobin.home.dto;

import com.xiaobin.home.entity.Files;

import java.util.List;

public record FileTokenContext(Files file, Integer userId, Long foldId, List<Long> foldIds) {
}
