package com.xiaobin.home.entity;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.Objects;

@Getter
@Setter
public class FileMediaStreamId implements Serializable {
    private Long fileId;
    private Integer streamIndex;

    public FileMediaStreamId() {}

    public FileMediaStreamId(Long fileId, Integer streamIndex) {
        this.fileId = fileId;
        this.streamIndex = streamIndex;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof FileMediaStreamId that)) return false;
        return Objects.equals(fileId, that.fileId) && Objects.equals(streamIndex, that.streamIndex);
    }

    @Override
    public int hashCode() {
        return Objects.hash(fileId, streamIndex);
    }
}
