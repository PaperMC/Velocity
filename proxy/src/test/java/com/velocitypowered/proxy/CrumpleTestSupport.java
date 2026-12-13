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

package com.velocitypowered.proxy;

import io.papermc.crumple.Crumple;
import io.papermc.crumple.CrumpleOptions;

/**
 * Ensures {@link Crumple} is available and is loaded exactly once.
 *
 * <p>Call {@link CrumpleTestSupport#load()} in a {@code @BeforeAll static void setUpCrumple()}
 * method in every test class that (in)directly calls Crumple methods.
 */
public final class CrumpleTestSupport {

  private static boolean loaded;

  private CrumpleTestSupport() {
  }

  /**
   * Loads {@link Crumple} exactly once.
   */
  public static synchronized void load() {
    if (!loaded) {
      Crumple.load(CrumpleOptions.defaults()
          .withNativesEnabled(true));
      loaded = true;
    }
  }
}
