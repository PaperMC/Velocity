/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.config.migration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.velocitypowered.proxy.config.PingPassthroughMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PingPassthroughMigrationTest {

  private static final Logger LOGGER = LogManager.getLogger(PingPassthroughMigrationTest.class);

  private final PingPassthroughMigration migration = new PingPassthroughMigration();
  private final List<CommentedFileConfig> openConfigs = new ArrayList<>();

  @TempDir
  Path tempDir;

  private CommentedFileConfig openConfig(String body) throws IOException {
    // One directory per config so the autosaving handles of a test never share a file.
    Path file = Files.createTempDirectory(this.tempDir, "config").resolve("velocity.toml");
    Files.writeString(file, body);

    CommentedFileConfig config = CommentedFileConfig.builder(file)
        .autosave()
        .preserveInsertionOrder()
        .sync()
        .build();
    config.load();
    this.openConfigs.add(config);
    return config;
  }

  @AfterEach
  void closeConfigs() {
    for (CommentedFileConfig config : this.openConfigs) {
      config.close();
    }
    this.openConfigs.clear();
  }

  private static void assertPassthrough(CommentedFileConfig config, boolean version,
      boolean players, boolean description, boolean favicon, boolean modinfo) {
    Object passthrough = config.get("ping-passthrough");
    assertInstanceOf(Config.class, passthrough, "ping-passthrough must be a table");

    Config table = (Config) passthrough;
    assertEquals(version, table.get("version"), "version");
    assertEquals(players, table.get("players"), "players");
    assertEquals(description, table.get("description"), "description");
    assertEquals(favicon, table.get("favicon"), "favicon");
    assertEquals(modinfo, table.get("modinfo"), "modinfo");

    assertDoesNotThrow(() -> PingPassthroughMode.fromConfig(table));
  }

  @Test
  void migratesLegacyStringBefore29() throws IOException {
    CommentedFileConfig config = openConfig("""
        config-version = "2.8"
        ping-passthrough = "ALL"
        """);

    assertTrue(this.migration.shouldMigrate(config));
    this.migration.migrate(config, LOGGER);

    assertPassthrough(config, true, true, true, true, true);
    assertEquals("2.9", config.get("config-version"));
  }

  @Test
  void migratesScalarValueInNewerVersionedConfig() throws IOException {
    // The shape reported in the issue: the version stamp was raised past 2.9 by hand while the
    // option kept its pre-2.9 scalar value, so a version-only check leaves the config unparsable.
    CommentedFileConfig config = openConfig("""
        config-version = "3.0"
        ping-passthrough = "all"
        """);

    assertTrue(this.migration.shouldMigrate(config));
    this.migration.migrate(config, LOGGER);

    assertPassthrough(config, true, true, true, true, true);
    assertEquals("2.9", config.get("config-version"), "the stamp is normalised on migration");
  }

  @Test
  void migratesLegacyBooleans() throws IOException {
    CommentedFileConfig enabled = openConfig("""
        config-version = "2.8"
        ping-passthrough = true
        """);
    assertTrue(this.migration.shouldMigrate(enabled));
    this.migration.migrate(enabled, LOGGER);
    assertPassthrough(enabled, true, true, true, true, true);

    CommentedFileConfig disabled = openConfig("""
        config-version = "2.9"
        ping-passthrough = false
        """);
    assertTrue(this.migration.shouldMigrate(disabled));
    this.migration.migrate(disabled, LOGGER);
    assertPassthrough(disabled, false, false, false, false, false);
  }

  @Test
  void migratesOnlyTheRequestedLegacyModes() throws IOException {
    CommentedFileConfig mods = openConfig("""
        config-version = "2.8"
        ping-passthrough = "MODS"
        """);
    this.migration.migrate(mods, LOGGER);
    assertPassthrough(mods, false, false, false, false, true);

    CommentedFileConfig disabled = openConfig("""
        config-version = "2.8"
        ping-passthrough = "DISABLED"
        """);
    this.migration.migrate(disabled, LOGGER);
    assertPassthrough(disabled, false, false, false, false, false);
  }

  @Test
  void unknownLegacyValueDisablesPassthrough() throws IOException {
    CommentedFileConfig config = openConfig("""
        config-version = "2.8"
        ping-passthrough = "NOT_A_REAL_MODE"
        """);

    assertTrue(this.migration.shouldMigrate(config));
    this.migration.migrate(config, LOGGER);

    assertPassthrough(config, false, false, false, false, false);
  }

  @Test
  void migratesAnyNonSectionValue() throws IOException {
    // The trigger keys off the shape rather than the exact type, so anything that would reach
    // PingPassthroughMode.fromConfig as a non-section gets repaired instead of killing the proxy.
    CommentedFileConfig numeric = openConfig("""
        config-version = "2.9"
        ping-passthrough = 1
        """);
    assertTrue(this.migration.shouldMigrate(numeric));
    this.migration.migrate(numeric, LOGGER);
    assertPassthrough(numeric, false, false, false, false, false);

    CommentedFileConfig list = openConfig("""
        config-version = "2.9"
        ping-passthrough = ["ALL"]
        """);
    assertTrue(this.migration.shouldMigrate(list));
    this.migration.migrate(list, LOGGER);
    assertPassthrough(list, false, false, false, false, false);
  }

  @Test
  void leavesAlreadyMigratedConfigUntouched() throws IOException {
    CommentedFileConfig config = openConfig("""
        config-version = "2.9"

        [ping-passthrough]
        version = false
        players = true
        description = false
        favicon = false
        modinfo = false
        """);

    assertFalse(this.migration.shouldMigrate(config));

    assertPassthrough(config, false, true, false, false, false);
  }

  @Test
  void keepsSectionUnderOlderStamp() throws IOException {
    // The version gate also fires for a hand-edited file that already has the section, and
    // rewriting it there would throw away the values the user typed.
    CommentedFileConfig config = openConfig("""
        config-version = "2.8"

        [ping-passthrough]
        version = false
        players = true
        description = false
        favicon = false
        modinfo = false
        """);

    assertTrue(this.migration.shouldMigrate(config));
    this.migration.migrate(config, LOGGER);

    assertPassthrough(config, false, true, false, false, false);
    assertEquals("2.9", config.get("config-version"), "the stamp is normalised on migration");
  }

  @Test
  void skipsConfigWithoutAnyPassthroughOption() throws IOException {
    CommentedFileConfig config = openConfig("""
        config-version = "2.9"
        motd = "A Velocity Server"
        """);

    assertFalse(this.migration.shouldMigrate(config));
  }

  @Test
  void migratedConfigSurvivesReload() throws IOException {
    Path file = this.tempDir.resolve("velocity.toml");
    Files.writeString(file, """
        config-version = "2.9"
        ping-passthrough = "ALL"
        """);

    try (CommentedFileConfig config = CommentedFileConfig.builder(file)
        .autosave()
        .preserveInsertionOrder()
        .sync()
        .build()) {
      config.load();
      this.migration.migrate(config, LOGGER);
      config.save();
    }

    try (CommentedFileConfig reloaded = CommentedFileConfig.builder(file)
        .autosave()
        .preserveInsertionOrder()
        .sync()
        .build()) {
      reloaded.load();

      assertPassthrough(reloaded, true, true, true, true, true);
      assertFalse(this.migration.shouldMigrate(reloaded), "the migrated file must be stable");

      Config passthrough = reloaded.get("ping-passthrough");
      assertTrue(PingPassthroughMode.fromConfig(passthrough).enabled());
    }
  }
}
