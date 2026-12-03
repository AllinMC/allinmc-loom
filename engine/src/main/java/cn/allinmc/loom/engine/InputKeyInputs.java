package cn.allinmc.loom.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public sealed interface InputKeyInputs permits InputKeyInputs.Minecraft, InputKeyInputs.Loader,
        InputKeyInputs.Mapping, InputKeyInputs.Overlay, InputKeyInputs.Compile, InputKeyInputs.Remap {
    static <T> T required(T value, String fieldPath) {
        if (value == null) {
            throw InputKeyException.invalid(fieldPath, "不能为空");
        }
        return value;
    }

    static String requiredString(String value, String fieldPath) {
        return required(value, fieldPath);
    }

    static Map<String, String> copyStringMap(Map<String, String> source, String fieldPath) {
        required(source, fieldPath);
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                throw InputKeyException.invalid(fieldPath, "键必须是字符串");
            }
            if (!(entry.getValue() instanceof String)) {
                throw InputKeyException.invalid(fieldPath + "." + entry.getKey(), "值必须是字符串且不能为空");
            }
            copy.put((String) entry.getKey(), (String) entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }

    static List<String> copyStrings(List<String> source, String fieldPath) {
        required(source, fieldPath);
        List<String> copy = new ArrayList<>(source.size());
        for (int index = 0; index < source.size(); index++) {
            Object value = source.get(index);
            if (!(value instanceof String)) {
                throw InputKeyException.invalid(fieldPath + "[" + index + "]", "必须是字符串且不能为空");
            }
            copy.add((String) value);
        }
        return List.copyOf(copy);
    }

    static List<TransformationStep> copyTransformationSteps(
            List<TransformationStep> source, String fieldPath) {
        required(source, fieldPath);
        List<TransformationStep> copy = new ArrayList<>(source.size());
        for (int index = 0; index < source.size(); index++) {
            Object value = source.get(index);
            if (!(value instanceof TransformationStep)) {
                throw InputKeyException.invalid(fieldPath + "[" + index + "]", "必须是转换步骤且不能为空");
            }
            copy.add((TransformationStep) value);
        }
        return List.copyOf(copy);
    }

    static Set<OverlayEntry> copyOverlayEntries(Set<OverlayEntry> source, String fieldPath) {
        required(source, fieldPath);
        Set<OverlayEntry> copy = new LinkedHashSet<>();
        int index = 0;
        for (Object value : source) {
            if (!(value instanceof OverlayEntry)) {
                throw InputKeyException.invalid(fieldPath + "[" + index + "]", "必须是覆盖条目且不能为空");
            }
            copy.add((OverlayEntry) value);
            index++;
        }
        return Collections.unmodifiableSet(copy);
    }

    static List<ClasspathEntry> copyClasspathEntries(List<ClasspathEntry> source, String fieldPath) {
        required(source, fieldPath);
        List<ClasspathEntry> copy = new ArrayList<>(source.size());
        for (int index = 0; index < source.size(); index++) {
            Object value = source.get(index);
            if (!(value instanceof ClasspathEntry)) {
                throw InputKeyException.invalid(fieldPath + "[" + index + "]", "必须是 classpath 条目且不能为空");
            }
            copy.add((ClasspathEntry) value);
        }
        return List.copyOf(copy);
    }

    static List<ProcessorEntry> copyProcessorEntries(List<ProcessorEntry> source, String fieldPath) {
        required(source, fieldPath);
        List<ProcessorEntry> copy = new ArrayList<>(source.size());
        for (int index = 0; index < source.size(); index++) {
            Object value = source.get(index);
            if (!(value instanceof ProcessorEntry)) {
                throw InputKeyException.invalid(fieldPath + "[" + index + "]", "必须是 processor 条目且不能为空");
            }
            copy.add((ProcessorEntry) value);
        }
        return List.copyOf(copy);
    }

    public record Minecraft(
            String coordinate,
            String artifactType,
            String contentSha256,
            Map<String, String> metadata,
            Map<String, String> provenance) implements InputKeyInputs {
        public Minecraft {
            coordinate = requiredString(coordinate, "coordinate");
            artifactType = requiredString(artifactType, "artifactType");
            contentSha256 = requiredString(contentSha256, "contentSha256");
            metadata = copyStringMap(metadata, "metadata");
            provenance = copyStringMap(provenance, "provenance");
        }
    }

    public record Loader(
            String coordinate,
            String version,
            String contentSha256,
            Map<String, String> metadata,
            Map<String, String> provenance) implements InputKeyInputs {
        public Loader {
            coordinate = requiredString(coordinate, "coordinate");
            version = requiredString(version, "version");
            contentSha256 = requiredString(contentSha256, "contentSha256");
            metadata = copyStringMap(metadata, "metadata");
            provenance = copyStringMap(provenance, "provenance");
        }
    }

    public record Mapping(
            String providerId,
            String mappingVersion,
            String sourceNamespace,
            String targetNamespace,
            String contentSha256,
            List<TransformationStep> transformations,
            Map<String, String> options,
            Map<String, String> provenance) implements InputKeyInputs {
        public Mapping {
            providerId = requiredString(providerId, "providerId");
            mappingVersion = requiredString(mappingVersion, "mappingVersion");
            sourceNamespace = requiredString(sourceNamespace, "sourceNamespace");
            targetNamespace = requiredString(targetNamespace, "targetNamespace");
            contentSha256 = requiredString(contentSha256, "contentSha256");
            transformations = copyTransformationSteps(transformations, "transformations");
            options = copyStringMap(options, "options");
            provenance = copyStringMap(provenance, "provenance");
        }
    }

    public record Overlay(
            Set<OverlayEntry> entries,
            List<String> layerOrder,
            String resourceStrategy,
            Map<String, String> provenance) implements InputKeyInputs {
        public Overlay {
            entries = copyOverlayEntries(entries, "entries");
            layerOrder = copyStrings(layerOrder, "layerOrder");
            resourceStrategy = requiredString(resourceStrategy, "resourceStrategy");
            provenance = copyStringMap(provenance, "provenance");
        }
    }

    public record Compile(
            String overlayKey,
            List<ClasspathEntry> classpath,
            List<ProcessorEntry> processors,
            String compilerId,
            String compilerVersion,
            String compilerContentSha256,
            int release,
            List<String> arguments,
            Map<String, String> provenance) implements InputKeyInputs {
        public Compile {
            overlayKey = requiredString(overlayKey, "overlayKey");
            classpath = copyClasspathEntries(classpath, "classpath");
            processors = copyProcessorEntries(processors, "processors");
            compilerId = requiredString(compilerId, "compilerId");
            compilerVersion = requiredString(compilerVersion, "compilerVersion");
            compilerContentSha256 = requiredString(compilerContentSha256, "compilerContentSha256");
            arguments = copyStrings(arguments, "arguments");
            provenance = copyStringMap(provenance, "provenance");
        }
    }

    public record Remap(
            String compiledContentSha256,
            String mappingKey,
            String remapperId,
            String remapperVersion,
            String remapperContentSha256,
            Map<String, String> options,
            Map<String, String> provenance) implements InputKeyInputs {
        public Remap {
            compiledContentSha256 = requiredString(compiledContentSha256, "compiledContentSha256");
            mappingKey = requiredString(mappingKey, "mappingKey");
            remapperId = requiredString(remapperId, "remapperId");
            remapperVersion = requiredString(remapperVersion, "remapperVersion");
            remapperContentSha256 = requiredString(remapperContentSha256, "remapperContentSha256");
            options = copyStringMap(options, "options");
            provenance = copyStringMap(provenance, "provenance");
        }
    }

    public record TransformationStep(
            String stepId,
            String fromNamespace,
            String toNamespace,
            String toolId,
            String toolVersion) {
        public TransformationStep {
            stepId = requiredString(stepId, "stepId");
            fromNamespace = requiredString(fromNamespace, "fromNamespace");
            toNamespace = requiredString(toNamespace, "toNamespace");
            toolId = requiredString(toolId, "toolId");
            toolVersion = requiredString(toolVersion, "toolVersion");
        }
    }

    public record OverlayEntry(
            String logicalPath,
            String fileType,
            String contentSha256,
            String strategy) {
        public OverlayEntry {
            logicalPath = requiredString(logicalPath, "logicalPath");
            fileType = requiredString(fileType, "fileType");
            contentSha256 = requiredString(contentSha256, "contentSha256");
            strategy = requiredString(strategy, "strategy");
        }
    }

    public record ClasspathEntry(String coordinate, String contentSha256) {
        public ClasspathEntry {
            coordinate = requiredString(coordinate, "coordinate");
            contentSha256 = requiredString(contentSha256, "contentSha256");
        }
    }

    public record ProcessorEntry(String coordinate, String contentSha256) {
        public ProcessorEntry {
            coordinate = requiredString(coordinate, "coordinate");
            contentSha256 = requiredString(contentSha256, "contentSha256");
        }
    }
}
