package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.DatabaseStatus;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingLock;
import cn.allinmc.loom.model.MappingLock.Database;
import cn.allinmc.loom.model.MappingLock.Mapping;
import cn.allinmc.loom.model.MappingLock.Proof;
import cn.allinmc.loom.model.MappingLock.Target;
import cn.allinmc.loom.model.MappingLockException;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.VersionDatabaseSnapshot;
import cn.allinmc.loom.model.VersionRecord;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/** 项目锁的只读重放与显式更新；解析期间不持有发布保护。 */
public final class MappingLockWorkflow {
    private MappingLockWorkflow() {
    }

    public static void validate(Path projectDir, LoomSnapshot dsl, Path catalog, Path database, Path digest, Path schema) {
        run(false, projectDir, dsl, catalog, database, digest, schema);
    }

    public static void update(Path projectDir, LoomSnapshot dsl, Path catalog, Path database, Path digest, Path schema) {
        run(true, projectDir, dsl, catalog, database, digest, schema);
    }

    private static void run(boolean update, Path projectDir, LoomSnapshot dsl, Path catalog, Path database, Path digest, Path schema) {
        // 只有确定无锁时才跳过。悬空的锁链接、无法判断的路径仍交给发布器检查。
        if (!update && catalog == null && projectDir != null
                && Files.notExists(projectDir.resolve("gradle/allinmc-loom.lock"), LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> inputs = Stream.of(catalog, database, digest, schema).filter(Objects::nonNull).toList();
        byte[] before = MappingLockPublisher.read(projectDir, inputs);
        if (!update && before == null) {
            if (catalog == null) {
                return;
            }
            throw error("MISSING", "gradle/allinmc-loom.lock", "映射锁不存在，请显式运行 loomUpdateLock");
        }
        // 即使是显式更新，也不能把未知版本或损坏旧锁当作无锁。
        MappingLock previous = before == null ? null : MappingLockCodec.read(before);
        requireInput(catalog, "loom.mappings.fixtureCatalog");
        requireInput(database, "loom.database.snapshot");
        requireInput(digest, "loom.database.digest");
        requireInput(schema, "loom.database.schema");
        if (!"auto".equals(dsl.mappings().policy())) {
            throw error("INPUT", "loom.mappings.policy", "锁流程仅支持 auto 策略");
        }
        if (!dsl.mappings().options().isEmpty()) {
            String key = dsl.mappings().options().keySet().iterator().next();
            throw error("INPUT", "loom.mappings.options." + key, "锁流程不支持此映射选项");
        }
        MappingFixtureCatalog fixture = MappingFixtureCatalog.read(catalog);
        VersionDatabaseSnapshot db = MappingLockDatabase.load(database, digest, schema, fixture);
        var identity = new Database(db.schema(), db.snapshotId(), lower(db.contentSha256()));
        if (!update) {
            same(previous.database().schema(), identity.schema(), "database.schema", "数据库快照");
            same(previous.database().snapshotId(), identity.snapshotId(), "database.snapshotId", "数据库快照");
            same(previous.database().contentSha256(), identity.contentSha256(), "database.contentSha256", "数据库快照");
        }
        var bindings = bind(dsl.targets(), db.records(), fixture, update ? null : previous);
        var resolved = new ArrayList<Target>();
        for (var binding : bindings) {
            Target locked = binding.locked();
            var candidate = MappingFixtureCatalog.resolve(binding.entry(), binding.request(),
                    locked == null ? null : locked.mapping().selection());
            Mapping selected = project(candidate, binding.record().id());
            if (locked != null) {
                checkMapping(locked.mapping(), selected, locked.recordId());
            } else {
                resolved.add(target(binding.record(), selected));
            }
        }
        if (update) {
            byte[] next = MappingLockCodec.write(new MappingLock(identity, resolved));
            MappingLockCodec.read(next);
            MappingLockPublisher.publish(projectDir, inputs, before, next);
        }
    }

    private record Binding(LoomTarget request, VersionRecord record, JsonNode entry, Target locked) {
    }

    private static List<Binding> bind(List<LoomTarget> requests, List<VersionRecord> records, MappingFixtureCatalog catalog,
            MappingLock replay) {
        var requested = new HashSet<>(requests);
        if (requested.isEmpty() || requested.size() != requests.size()) {
            throw error("TARGET", "loom.targets", "请求目标不能缺失或重复");
        }
        Map<LoomTarget, VersionRecord> byPair = new HashMap<>();
        for (VersionRecord record : records) {
            var pair = new LoomTarget(record.minecraft(), record.loader());
            if (requested.contains(pair) && byPair.putIfAbsent(pair, record) != null) {
                throw error("TARGET", "loom.targets", "请求目标对应多条数据库记录：" + byPair.get(pair).id() + "、" + record.id());
            }
        }
        Map<String, Target> locked = new HashMap<>();
        if (replay != null) {
            for (Target target : replay.targets()) {
                locked.put(target.recordId(), target);
            }
            if (locked.size() != requested.size()) {
                throw error("TARGET", "targets", "锁定目标集合与当前请求不一致");
            }
        }
        var bindings = new ArrayList<Binding>();
        for (LoomTarget pair : requests) {
            var record = byPair.get(pair);
            if (record == null) {
                throw error("TARGET", "loom.targets", "数据库中没有请求的目标 " + pair.minecraftVersion() + "/" + pair.loader().value());
            }
            if (record.status() == DatabaseStatus.UNSUPPORTED) {
                throw error("TARGET", "targets.status", "数据库标记记录 " + record.id() + " 为 unsupported");
            }
            Target target = locked.get(record.id());
            if (replay != null) {
                if (target == null || !record.minecraft().equals(target.minecraftVersion())
                        || !record.loader().value().equals(target.loader())) {
                    throw error("TARGET", "targets.recordId", "锁中没有匹配当前目标身份的记录 " + record.id());
                }
                same(target.loaderVersion(), record.loaderVersion(), "targets.loaderVersion", record.id());
                same(target.backend(), record.backend(), "targets.backend", record.id());
                same(target.toolchainProfile(), record.toolchainProfile(), "targets.toolchainProfile", record.id());
                same(target.status(), record.status().value(), "targets.status", record.id());
            }
            bindings.add(new Binding(pair, record, catalog.target(record.id()), target));
        }
        return bindings;
    }

    private static Target target(VersionRecord record, Mapping mapping) {
        return new Target(record.id(), record.minecraft(), record.loader().value(), record.loaderVersion(),
                record.backend(), record.toolchainProfile(), record.status().value(), mapping);
    }

    private static Mapping project(MappingCandidate candidate, String recordId) {
        var s = candidate.selection();
        var selection = new MappingSelection(s.providerId(), s.mappingVersion(), s.sourceNamespace(), s.targetNamespace(),
                lower(s.contentSha256()));
        var p = candidate.provenance();
        proofText(p.upstreamRevision(), "upstreamRevision", recordId);
        proofText(p.parserVersion(), "parserVersion", recordId);
        for (int i = 0; i < p.evidence().size(); i++) {
            proofText(p.evidence().get(i), "evidence[" + i + "]", recordId);
        }
        var proof = new Proof(p.sourceName(), p.sourceUri(), p.upstreamRevision(), lower(p.contentSha256()), p.parserVersion(),
                p.schemaVersion(), p.evidence());
        return new Mapping(selection, candidate.sourceUri(), proof, candidate.capabilities(), candidate.transformationPath());
    }

    private static void proofText(String value, String field, String recordId) {
        if (value.isBlank()) {
            throw error("INPUT", "targets.mapping.provenance." + field, "记录 " + recordId + " 的来源证明字段不能为空");
        }
    }

    private static void checkMapping(Mapping locked, Mapping actual, String id) {
        String prefix = "targets.mapping.";
        same(locked.selection(), actual.selection(), prefix + "selection", id);
        same(locked.sourceUri(), actual.sourceUri(), prefix + "sourceUri", id);
        Proof a = locked.provenance();
        Proof b = actual.provenance();
        String p = prefix + "provenance.";
        same(a.sourceName(), b.sourceName(), p + "sourceName", id);
        same(a.sourceUri(), b.sourceUri(), p + "sourceUri", id);
        same(a.upstreamRevision(), b.upstreamRevision(), p + "upstreamRevision", id);
        same(a.contentSha256(), b.contentSha256(), p + "contentSha256", id);
        same(a.parserVersion(), b.parserVersion(), p + "parserVersion", id);
        same(a.schemaVersion(), b.schemaVersion(), p + "schemaVersion", id);
        same(a.evidence(), b.evidence(), p + "evidence", id);
        same(locked.capabilities(), actual.capabilities(), prefix + "capabilities", id);
        same(locked.transformationPath(), actual.transformationPath(), prefix + "transformationPath", id);
    }

    private static void same(Object expected, Object actual, String path, String id) {
        if (!Objects.equals(expected, actual)) {
            throw error("DRIFT", path, id + " 与锁定值不一致");
        }
    }

    private static void requireInput(Path input, String field) {
        if (input == null || !Files.isRegularFile(input)) {
            throw error("INPUT", field, "请指定可读取的本地输入文件");
        }
    }

    private static String lower(String sha256) {
        return sha256.toLowerCase(Locale.ROOT);
    }

    private static MappingLockException error(String suffix, String field, String message) {
        return new MappingLockException("AICL-LOCK-" + suffix, field, message);
    }
}
