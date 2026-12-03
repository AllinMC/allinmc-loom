package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fixture.FixtureIdentities;
import cn.allinmc.loom.model.LoaderId;
import java.util.regex.Pattern;

/** 已声明的演练请求槽位；按版本与加载器判等，不以任务名或令牌判等。 */
public final class FixtureTargetSlot {
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private final String minecraftVersion;
    private final LoaderId loaderId;
    private final String token;

    private FixtureTargetSlot(String minecraftVersion, LoaderId loaderId) {
        this.minecraftVersion = minecraftVersion;
        this.loaderId = loaderId;
        this.token = FixtureIdentities.slotToken(minecraftVersion, loaderId);
    }

    public static FixtureTargetSlot of(String minecraftVersion, String loaderId) {
        if (minecraftVersion == null || !VERSION.matcher(minecraftVersion).matches()) {
            throw invalid("版本必须匹配 " + VERSION.pattern());
        }
        LoaderId loader = LoaderId.tryParse(loaderId)
                .orElseThrow(() -> invalid("加载器必须是 fabric、forge 或 neoforge"));
        return new FixtureTargetSlot(minecraftVersion, loader);
    }

    public String minecraftVersion() {
        return minecraftVersion;
    }

    public LoaderId loaderId() {
        return loaderId;
    }

    public String token() {
        return token;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FixtureTargetSlot slot
                && minecraftVersion.equals(slot.minecraftVersion) && loaderId == slot.loaderId;
    }

    @Override
    public int hashCode() {
        return 31 * minecraftVersion.hashCode() + loaderId.hashCode();
    }

    private static FixtureExecutionException invalid(String message) {
        return new FixtureExecutionException("AICL-EXECUTION-SLOT-INVALID", "loom.planner.target", message);
    }
}
