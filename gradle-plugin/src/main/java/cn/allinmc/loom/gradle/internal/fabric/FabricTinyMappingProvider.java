package cn.allinmc.loom.gradle.internal.fabric;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.mappingio.MappedElementKind;
import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.MappingVisitor;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.tinyremapper.IMappingProvider;

/** 将受控 Tiny v2 映射事实适配为 tiny-remapper 的映射提供者。 */
final class FabricTinyMappingProvider implements IMappingProvider {
    private final Path mappingPath;
    private final String targetNamespace;

    FabricTinyMappingProvider(Path mappingPath, String targetNamespace) {
        if (!"named".equals(targetNamespace) && !"intermediary".equals(targetNamespace)) {
            throw new IllegalArgumentException("不支持的 Tiny v2 目标命名空间");
        }
        this.mappingPath = mappingPath;
        this.targetNamespace = targetNamespace;
    }

    @Override
    public void load(MappingAcceptor output) {
        try {
            MappingReader.read(mappingPath, MappingFormat.TINY_2_FILE, new Visitor(output, targetNamespace));
        } catch (IOException exception) {
            throw new IllegalArgumentException("无法读取 Tiny v2 映射", exception);
        }
    }

    private static final class Visitor implements MappingVisitor {
        private final MappingAcceptor output;
        private final String targetNamespace;
        private boolean namespacesVerified;
        private String currentClass;
        private String currentMember;
        private String currentDescriptor;
        private MappedElementKind currentKind;

        private Visitor(MappingAcceptor output, String targetNamespace) {
            this.output = output;
            this.targetNamespace = targetNamespace;
        }

        @Override
        public void visitNamespaces(String srcNamespace, List<String> dstNamespaces) {
            if (!"official".equals(srcNamespace) || !dstNamespaces.equals(List.of(targetNamespace))) {
                throw new IllegalArgumentException("Tiny v2 映射必须是 official -> " + targetNamespace + " 单目标命名空间");
            }
            namespacesVerified = true;
        }

        @Override
        public boolean visitClass(String srcName) {
            currentClass = srcName;
            currentMember = null;
            currentDescriptor = null;
            currentKind = MappedElementKind.CLASS;
            return true;
        }

        @Override
        public boolean visitField(String srcName, String srcDesc) {
            currentMember = srcName;
            currentDescriptor = srcDesc;
            currentKind = MappedElementKind.FIELD;
            return true;
        }

        @Override
        public boolean visitMethod(String srcName, String srcDesc) {
            currentMember = srcName;
            currentDescriptor = srcDesc;
            currentKind = MappedElementKind.METHOD;
            return true;
        }

        @Override
        public boolean visitMethodArg(int argPosition, int lvIndex, String srcName) {
            currentMember = srcName;
            currentDescriptor = Integer.toString(lvIndex);
            currentKind = MappedElementKind.METHOD_ARG;
            return true;
        }

        @Override
        public boolean visitMethodVar(int lvIndex, int startOpIdx, int endOpIdx, int asmIndex, String srcName) {
            currentMember = srcName;
            currentDescriptor = Integer.toString(lvIndex);
            currentKind = MappedElementKind.METHOD_VAR;
            return true;
        }

        @Override
        public void visitDstName(MappedElementKind targetKind, int namespace, String dstName) {
            if (namespace != 0 || dstName == null || dstName.isEmpty()) {
                return;
            }
            if (targetKind == MappedElementKind.CLASS) {
                output.acceptClass(currentClass, dstName);
            } else if (targetKind == MappedElementKind.FIELD && currentKind == MappedElementKind.FIELD) {
                output.acceptField(new Member(currentClass, currentMember, currentDescriptor), dstName);
            } else if (targetKind == MappedElementKind.METHOD && currentKind == MappedElementKind.METHOD) {
                output.acceptMethod(new Member(currentClass, currentMember, currentDescriptor), dstName);
            }
        }

        @Override
        public boolean visitHeader() {
            return true;
        }

        @Override
        public boolean visitContent() {
            return true;
        }

        @Override
        public boolean visitEnd() {
            if (!namespacesVerified) {
                throw new IllegalArgumentException("Tiny v2 映射缺少受控命名空间事实");
            }
            return true;
        }

        @Override
        public void visitComment(MappedElementKind targetKind, String comment) {
            // 注释不参与 remap 身份和输出映射。
        }
    }
}
