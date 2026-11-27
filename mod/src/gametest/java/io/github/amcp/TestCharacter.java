package io.github.amcp;

import com.player2.playerengine.PlayerEngineController;
import io.github.amcp.snapshot.EventJournal;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * CharacterContext for GameTests that construct one subsystem on purpose. It
 * wires exactly what a CharacterRuntime would wire, so a subsystem under test
 * cannot reach any other character's state.
 */
final class TestCharacter implements CharacterContext {
    private final EventJournal journal = new EventJournal();
    private final PerceptionEvents perception = new PerceptionEvents(journal, () -> this.tick);
    private final List<String> spoken = new ArrayList<>();
    private ServerPlayer body;
    private IntentArbiter arbiter = new IntentArbiter(perception);
    private SafetyGovernor safety;
    private PuppetDriver driver;
    private PlayerEngineController controller;
    private long tick;
    private boolean building;

    TestCharacter() {
        safety = new SafetyGovernor(this);
        safety.bindPerception(perception);
    }

    TestCharacter body(ServerPlayer body) {
        this.body = body;
        return this;
    }

    TestCharacter arbiter(IntentArbiter arbiter) {
        this.arbiter = arbiter;
        return this;
    }

    TestCharacter driver(PuppetDriver driver) {
        this.driver = driver;
        return this;
    }

    TestCharacter controller(PlayerEngineController controller) {
        this.controller = controller;
        return this;
    }

    TestCharacter building(boolean building) {
        this.building = building;
        return this;
    }

    @Override
    public long tick() {
        return tick;
    }

    void advance(long ticks) {
        tick += ticks;
    }

    @Override
    public ServerPlayer body() {
        return body;
    }

    @Override
    public IntentArbiter arbiter() {
        return arbiter;
    }

    @Override
    public SafetyGovernor safety() {
        return safety;
    }

    @Override
    public EventJournal journal() {
        return journal;
    }

    @Override
    public PuppetDriver driver() {
        if (driver == null && body != null) {
            driver = new PuppetDriver(body, this);
        }
        return driver;
    }

    @Override
    public PlayerEngineController controller() {
        return controller;
    }

    @Override
    public boolean building() {
        return building;
    }

    @Override
    public void speak(String line, int delayTicks) {
        spoken.add(line);
    }

    @Override
    public void interruptSpeech() {
        spoken.clear();
    }

    @Override
    public io.github.amcp.vision.VisionService vision() {
        return null;
    }

    @Override
    public String name() {
        return body == null ? "test-character" : body.getName().getString();
    }

    List<String> spoken() {
        return spoken;
    }

    PerceptionEvents perception() {
        return perception;
    }
}
