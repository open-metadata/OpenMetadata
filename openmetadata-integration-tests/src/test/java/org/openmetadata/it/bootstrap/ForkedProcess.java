/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.it.bootstrap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;

/**
 * A main class of the test class path run in a JVM of its own, which a test can stop cleanly, kill
 * outright, or freeze and resume with {@code SIGSTOP} and {@code SIGCONT}: the faults a server meets
 * in production, applied to a real process. The process halts by itself when the test JVM is gone,
 * as long as its main calls {@link #followParent()} first.
 */
public final class ForkedProcess implements AutoCloseable {
  private static final long PARENT_POLL_MILLIS = 1000;
  private static final Duration FORCE_AFTER = Duration.ofSeconds(10);

  private final Process process;
  private final Path log;

  private ForkedProcess(Process process, Path log) {
    this.process = process;
    this.log = log;
  }

  /** Starts {@code mainClass} with these system properties; its output goes to a file in target. */
  public static ForkedProcess start(
      String name, Class<?> mainClass, Map<String, String> systemProperties) {
    Map<String, String> properties = new HashMap<>(systemProperties);
    properties.put(ForkedServerLauncher.PARENT_PID, String.valueOf(ProcessHandle.current().pid()));
    properties.put("user.timezone", "UTC");
    Path log = ForkedJvm.logFile(name + ".log");
    return new ForkedProcess(
        ForkedJvm.launch(mainClass.getName(), List.of(), properties, log), log);
  }

  /** Called first by a forked main: halts the process once the test JVM that started it is gone. */
  public static void followParent() {
    long parent = Long.parseLong(System.getProperty(ForkedServerLauncher.PARENT_PID));
    Thread.ofPlatform()
        .name("forked-parent-watcher")
        .daemon(true)
        .start(() -> haltWhenGone(parent));
  }

  /** Waits until the process prints this line, failing early if it exits. */
  public void awaitLine(String line, Duration within) {
    Awaitility.await("'" + line + "' in " + log)
        .atMost(within)
        .pollInterval(Duration.ofMillis(100))
        .failFast("the process exited, see " + log, () -> !process.isAlive())
        .until(() -> output().contains(line));
  }

  public String output() {
    try {
      return Files.exists(log) ? Files.readString(log) : "";
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  public boolean isAlive() {
    return process.isAlive();
  }

  /** Stops the process as a server is stopped, and reports whether it exited within the grace. */
  public boolean stop(Duration grace) {
    process.destroy();
    return waitFor(grace);
  }

  /** Kills the process outright: no shutdown hook runs, as in a crash. */
  public void crash() {
    process.destroyForcibly();
    waitFor(FORCE_AFTER);
  }

  /** Freezes the process: it holds its connections and does nothing, as in a long pause. */
  public void freeze() {
    signal("STOP");
  }

  public void resume() {
    signal("CONT");
  }

  @Override
  public void close() {
    if (process.isAlive()) {
      resume();
      crash();
    }
  }

  private void signal(String name) {
    try {
      Process kill =
          new ProcessBuilder("kill", "-" + name, String.valueOf(process.pid()))
              .redirectErrorStream(true)
              .start();
      if (!kill.waitFor(10, TimeUnit.SECONDS) || kill.exitValue() != 0) {
        throw new IllegalStateException("kill -" + name + " failed for " + process.pid());
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  private boolean waitFor(Duration grace) {
    boolean exited = false;
    try {
      exited = process.waitFor(grace.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    return exited;
  }

  private static void haltWhenGone(long parent) {
    try {
      while (ProcessHandle.of(parent).map(ProcessHandle::isAlive).orElse(false)) {
        TimeUnit.MILLISECONDS.sleep(PARENT_POLL_MILLIS);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    Runtime.getRuntime().halt(1);
  }
}
