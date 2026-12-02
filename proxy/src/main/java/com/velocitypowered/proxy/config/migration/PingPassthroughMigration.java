/*
 * Copyright (C) 2024-2026 Velocity Contributors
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

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import java.util.Locale;
import org.apache.logging.log4j.Logger;

/**
 * Migrate the old ping passthrough entry to separate config entries.
 */
public final class PingPassthroughMigration implements ConfigurationMigration {
  @Override
  public boolean shouldMigrate(final CommentedFileConfig config) {
    final Object passthrough = config.get("ping-passthrough");
    // A config stamped with this version (or a higher one, e.g. hand-edited or carried over from a
    // newer build) can still hold the pre-2.9 value. Leaving it there makes
    // VelocityConfiguration#read throw a ClassCastException when it hands whatever it finds to
    // PingPassthroughMode.fromConfig, so migrate whenever the option is not a section.
    return configVersion(config) < 2.9
        || (passthrough != null && !(passthrough instanceof Config));
  }

  @Override
  public void migrate(final CommentedFileConfig config, final Logger logger) {
    // Get legacy ping passthrough value
    final Object legacyValue = config.get("ping-passthrough");
    if (legacyValue instanceof Config) {
      // A section may also appear under an older stamp, e.g. in a hand-edited file. It is already
      // in the shape the reader wants, so keep what the user wrote and only fix the stamp.
      config.set("config-version", "2.9");
      return;
    }

    final String legacyMode;
    if (legacyValue instanceof Boolean) {
      legacyMode = (Boolean) legacyValue ? "ALL" : "DISABLED";
    } else if (legacyValue == null) {
      legacyMode = "DISABLED";
    } else {
      legacyMode = legacyValue.toString().toUpperCase(Locale.ROOT);
    }
    boolean version = false;
    boolean players = false;
    boolean description = false;
    boolean favicon = false;
    boolean modinfo = false;

    switch (legacyMode) {
      case "ALL":
        version = true;
        players = true;
        description = true;
        favicon = true;
        modinfo = true;
        break;
      case "DESCRIPTION":
        description = true;
        modinfo = true;
        break;
      case "MODS":
        modinfo = true;
        break;
      case "DISABLED":
        break;
      default:
        if (legacyValue != null) {
          logger.warn("Unknown value '{}' for the legacy ping-passthrough option, defaulting to"
              + " DISABLED. The option has been replaced by the ping-passthrough.sub-options"
              + " (version, players, description, favicon, modinfo); please reconfigure it.",
              legacyValue);
        }
        break;
    }

    config.removeComment("ping-passthrough");
    config.remove("ping-passthrough");

    config.setComment("announce-forge",
        " Announce whether or not your server supports Forge. If you run a modded server, we\n"
            + " suggest turning this on.\n"
            + "\n"
            + " If your network runs one modpack consistently, consider using ping-passthrough.modinfo = true\n"
            + " instead for a nicer display in the server list.");

    config.set("ping-passthrough.version", version);
    config.setComment(
        "ping-passthrough.version",
        " Should Velocity pass the version number from the backend server when responding to server list ping requests?"
    );

    config.set("ping-passthrough.players", players);
    config.setComment(
        "ping-passthrough.players",
        " Should Velocity pass the player count from the backend server when responding to server list ping requests?"
    );

    config.set("ping-passthrough.description", description);
    config.setComment(
        "ping-passthrough.description",
        " Should Velocity pass the description from the backend server when responding to server list ping requests?"
    );

    config.set("ping-passthrough.favicon", favicon);
    config.setComment(
        "ping-passthrough.favicon",
        " Should Velocity pass the favicon (also known as the server icon) from the backend server when responding to server list ping requests?"
    );

    config.set("ping-passthrough.modinfo", modinfo);
    config.setComment(
        "ping-passthrough.modinfo",
        " Should Velocity pass the mod list from the backend server when responding to server list ping requests?"
    );

    config.set("config-version", "2.9");
  }
}
