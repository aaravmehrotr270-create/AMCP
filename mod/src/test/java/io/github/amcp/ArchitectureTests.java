package io.github.amcp;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;
import io.github.amcp.build.BuildCoordinator;
import io.github.amcp.build.BuildSession;
import io.github.amcp.exec.Actuator;
import io.github.amcp.memory.MemoryFacade;
import io.github.amcp.mind.ActionTools;
import io.github.amcp.mind.ChatTools;
import io.github.amcp.mind.MindLane;
import io.github.amcp.mind.MindRuntime;
import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.SnapshotPublisher;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

/** Architectural isolation and dependency direction guardrails (Vx3). */
final class ArchitectureTests {

    private static JavaClasses mainClasses() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("io.github.amcp");
    }

    @Test
    void mindDoesNotTouchWorld() {
        JavaClasses classes = mainClasses();
        ArchRule rule = noClasses()
                .that().resideInAPackage("io.github.amcp.mind..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "net.minecraft.world.level..",
                        "net.minecraft.world.entity..",
                        "net.minecraft.server..",
                        "io.github.amcp.exec..",
                        "io.github.amcp.embodiment..",
                        "io.github.amcp.build..");
        rule.check(classes);
    }

    @Test
    void packagesHaveNoCycles() {
        JavaClasses classes = mainClasses();
        ArchRule rule = SlicesRuleDefinition.slices()
                .matching("io.github.amcp.(*)..")
                .should().beFreeOfCycles();
        rule.check(classes);
    }

    /** v15 14.2/17: core jar must never import voice classes. */
    @Test
    void coreNeverImportsVoiceClasses() {
        JavaClasses classes = mainClasses();
        ArchRule rule = noClasses()
                .that().resideInAPackage("io.github.amcp..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "de.maxhenkel.voicechat..",
                        "su.plo.voice..",
                        "com.plasmo.voice..");
        rule.check(classes);
    }

    @Test
    void embodimentIsIsolated() {
        JavaClasses classes = mainClasses();
        ArchRule rule = noClasses()
                .that().resideInAPackage("io.github.amcp.embodiment..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "io.github.amcp.mind..",
                        "io.github.amcp.build..",
                        "io.github.amcp.exec..");
        rule.check(classes);
    }

    @Test
    void execDoesNotDependOnEmbodimentOrBuild() {
        JavaClasses classes = mainClasses();
        ArchRule rule = noClasses()
                .that().resideInAPackage("io.github.amcp.exec..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "io.github.amcp.embodiment..",
                        "io.github.amcp.build..",
                        "io.github.amcp.mind..");
        rule.check(classes);
    }

    /**
     * vx1 I1: no static field may hold per-character mutable state. The registry
     * owns them all behind instance fields; a static one is a shared-facade comeback.
     */
    @Test
    void noStaticPerCharacterState() {
        JavaClasses classes = mainClasses();
        Class<?>[] perCharacterTypes = {
                SafetyGovernor.class, FallClutchController.class, BodyResourceLock.class,
                MaterialHighlightEngine.class, IntentArbiter.class, EventJournal.class,
                PerceptionEvents.class, PuppetDriver.class, SnapshotPublisher.class,
                MindRuntime.class, MindLane.class, BuildSession.class, CharacterRuntime.class,
                ActionTools.class, ChatTools.class,
                AutonomousCoordinator.class, BuildCoordinator.class,
                ContainerService.class, WorldQueryService.class,
                WorldMemoryScanner.class, MemoryFacade.class,
                BodyActionDispatcher.class, RetreatPlanner.class, MovementRecovery.class,
                SmoothLocomotionController.class
        };
        for (Class<?> type : perCharacterTypes) {
            noFields()
                    .that().areStatic()
                    .and().areDeclaredInClassesThat().resideInAPackage("io.github.amcp..")
                    .should().haveRawType(type)
                    .check(classes);
        }
    }

    /** vx1 §18.4 A-4: Actuators live only in exec/ or build/. */
    @Test
    void actuatorsStayInExecOrBuild() {
        JavaClasses classes = mainClasses();
        ArchRule rule = noClasses()
                .that().implement(Actuator.class)
                .should().resideOutsideOfPackages("io.github.amcp.exec..", "io.github.amcp.build..");
        rule.check(classes);
    }

    /** vx1 §18.4 A-4: Mind submits intents; it never imports or drives actuators. */
    @Test
    void mindDoesNotDriveActuators() {
        JavaClasses classes = mainClasses();
        ArchRule rule = noClasses()
                .that().resideInAPackage("io.github.amcp.mind..")
                .should().dependOnClassesThat().resideInAPackage("io.github.amcp.exec..");
        rule.check(classes);
    }
}
