package dev.shewisoptweaks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

final class MvtCadence implements AutoCloseable {
    static final String SHELL_FUNCTIONS = """
            read_mvt() {
                dumpsys -t 3 oplus_vrr_service 2>/dev/null
            }

            has_target_strategy() {
                case "$1" in
                    *'MvtFpsStrategy{mode=165, render=55,'*) return 0 ;;
                    *) return 1 ;;
                esac
            }

            apply_mvt() {
                state=$(read_mvt) || return 1
                has_target_strategy "$state" || return 0

                case "$state" in
                    *'Mvt switch: false, Log:'*) printf '%s\\n' already-off; return 0 ;;
                    *'Mvt switch: true, Log: false'*) log=false ;;
                    *'Mvt switch: true, Log: true'*) log=true ;;
                    *) return 0 ;;
                esac

                dumpsys -t 3 oplus_vrr_service mvt false "$log" >/dev/null || return 1
                if state=$(read_mvt); then
                    case "$state" in
                        *"Mvt switch: false, Log: $log"*) printf '%s\\n' "$log"; return 0 ;;
                    esac
                fi

                restore_mvt "$log"
                return 1
            }

            restore_mvt() {
                state=$(read_mvt) || return 1
                has_target_strategy "$state" || return 0

                case "$state" in
                    *"Mvt switch: false, Log: $1"*)
                        dumpsys -t 3 oplus_vrr_service mvt true "$1" >/dev/null || return 1
                        state=$(read_mvt) || return 1
                        case "$state" in
                            *"Mvt switch: true, Log: $1"*) return 0 ;;
                            *) return 1 ;;
                        esac
                        ;;
                esac
            }
            """;

    enum Result {
        APPLIED,
        ACTIVE,
        SKIPPED,
        FAILED;

        boolean active() {
            return this == APPLIED || this == ACTIVE;
        }
    }

    private String previousLog;

    Result apply() {
        try {
            String result = run("apply_mvt");
            if ("true".equals(result) || "false".equals(result)) {
                previousLog = result;
                return Result.APPLIED;
            }
            return "already-off".equals(result) ? Result.ACTIVE : Result.SKIPPED;
        } catch (IOException failure) {
            System.err.println("Could not adjust MVT: " + failure.getMessage());
            return Result.FAILED;
        }
    }

    @Override
    public void close() {
        if (previousLog == null) {
            return;
        }

        try {
            run("restore_mvt " + previousLog);
            previousLog = null;
        } catch (IOException failure) {
            System.err.println("Could not restore MVT: " + failure.getMessage());
        }
    }

    private static String run(String command) throws IOException {
        var process = new ProcessBuilder("/system/bin/sh", "-c", SHELL_FUNCTIONS + command)
                .redirectErrorStream(true).start();
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("ColorOS did not confirm the requested cadence");
            }
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while checking the ColorOS cadence", interrupted);
        } finally {
            process.destroy();
        }
    }
}
