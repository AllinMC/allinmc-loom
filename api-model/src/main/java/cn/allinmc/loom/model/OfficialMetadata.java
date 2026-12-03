package cn.allinmc.loom.model;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/** 官方 Minecraft 版本元数据的不可变投影。 */
public record OfficialMetadata(
        String versionId,
        String type,
        String releaseTime,
        int javaMajor,
        Artifact clientArtifact,
        Artifact serverArtifact,
        Provenance provenance) {
    public OfficialMetadata(
            String versionId,
            String type,
            int javaMajor,
            Artifact clientArtifact,
            Artifact serverArtifact,
            Provenance provenance) {
        this(versionId, type, "1970-01-01T00:00:00Z", javaMajor, clientArtifact, serverArtifact, provenance);
    }

    public OfficialMetadata {
        versionId = required(versionId, "versionId");
        type = required(type, "type");
        releaseTime = required(releaseTime, "releaseTime");
        try {
            OffsetDateTime.parse(releaseTime);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("releaseTime 必须是 ISO_OFFSET_DATE_TIME", exception);
        }
        if (javaMajor <= 0) {
            throw new IllegalArgumentException("javaMajor 必须为正数");
        }
        if (clientArtifact == null || serverArtifact == null || provenance == null) {
            throw new IllegalArgumentException("官方元数据构件和来源不能为空");
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
