/*
 * podroid-launcher — decouples QEMU's lifetime from the app process.
 *
 * Why the change: this wrapper used to call prctl(PR_SET_PDEATHSIG, SIGKILL)
 * before exec'ing QEMU, which killed QEMU the moment the app process died.
 * That was fine for Linux guests (the VM is cheap to restart) but fatal for a
 * Windows ARM64 guest under TCG: it takes ~7.5 min to reach the desktop, and
 * any background app kill (MIUI background management on lock, force-stop,
 * lmkd) destroyed the boot in progress. Decoupling lets the VM survive the app
 * so a long TCG boot is not lost to a background kill.
 *
 * What this wrapper now does:
 *   - No PR_SET_PDEATHSIG: QEMU outlives the app process.
 *   - signal(SIGPIPE, SIG_IGN): QEMU's stderr is a pipe to the app's error
 *     drain. When the app dies the read end closes; without this, QEMU's next
 *     stderr write would SIGPIPE it to death (the very thing we're preventing).
 *   - setsid(): moves QEMU into its own session, out of the app's process
 *     group, so Android's process-group kill (am force-stop / lmkd / MIUI
 *     background management) does not reach it.
 *   - Writes its own pid (== QEMU's pid after execve) to $PODROID_PIDFILE so
 *     a later app launch can adopt this still-running QEMU instead of
 *     double-starting it. Set by the engine before ProcessBuilder.start().
 *
 * Args:
 *   argv[0] = launcher path (set by ProcessBuilder)
 *   argv[1] = real QEMU binary path
 *   argv[2..] = QEMU arguments
 *
 * Build (mirrors podroid-bridge):
 *   ${CC} --sysroot=${LLVM}/sysroot -target aarch64-linux-android28 \
 *       -fPIE -pie -Wl,-z,max-page-size=16384 \
 *       podroid-launcher.c -o libpodroid-launcher.so
 */

/* Bionic only exposes the cpu_set_t / CPU_SET / CPU_SETSIZE macros from
 * <sched.h> when _GNU_SOURCE is defined. Without it the affinity code below
 * does not compile — which is why the packaged libpodroid-launcher.so shipped
 * for weeks without it (the Docker build failed and the stale binary was kept). */
#define _GNU_SOURCE

#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <sched.h>
#include <errno.h>
#include <string.h>

/* Parse PODROID_BIG_CORES ("6,7") and pin ourselves to those CPUs before
 * exec'ing QEMU, so the VM (and its vCPU threads, which inherit the affinity)
 * run only on the performance cluster. Setting one's own affinity is a plain
 * Linux syscall, no privilege required. Best-effort: failure is non-fatal
 * (QEMU just stays unpinned). */
static void bind_big_cores(void) {
    const char *cores = getenv("PODROID_BIG_CORES");
    if (cores == NULL || cores[0] == '\0') return;
    cpu_set_t set;
    CPU_ZERO(&set);
    int any = 0;
    const char *p = cores;
    while (*p) {
        if (*p >= '0' && *p <= '9') {
            int c = 0;
            while (*p >= '0' && *p <= '9') {
                c = c * 10 + (*p - '0');
                p++;
            }
            if (c >= 0 && c < CPU_SETSIZE) {
                CPU_SET(c, &set);
                any = 1;
            }
        } else {
            p++;
        }
    }
    if (any && sched_setaffinity(0, sizeof(set), &set) != 0) {
        fprintf(stderr, "podroid-launcher: sched_setaffinity failed: %s\n", strerror(errno));
    }
}

int main(int argc, char *argv[]) {
    if (argc < 2) {
        fprintf(stderr, "podroid-launcher: usage: launcher <qemu-path> [args...]\n");
        return 2;
    }

    /* Ignore SIGPIPE so a write to a broken stderr pipe (read end owned by a
     * dead app process) is a clean EPIPE, not a fatal SIGPIPE. */
    (void)signal(SIGPIPE, SIG_IGN);

    /* Detach into our own session so process-group kills cannot reach QEMU.
     * Failure is non-fatal — we still launch QEMU, just without the
     * process-group protection (revert to surviving per-process only). */
    if (setsid() < 0) {
        /* We were already a group leader (rare): fall back to a new group. */
        (void)setpgid(0, 0);
    }

    /* Record our pid, which execve() preserves into QEMU, so a later app
     * launch can adopt the surviving VM instead of double-starting. */
    const char *pidfile = getenv("PODROID_PIDFILE");
    if (pidfile != NULL && pidfile[0] != '\0') {
        FILE *f = fopen(pidfile, "w");
        if (f != NULL) {
            fprintf(f, "%d\n", (int)getpid());
            fclose(f);
        }
    }

    /* Pin to the big cores if the engine asked (see QemuEngine.bindBigCore). */
    bind_big_cores();

    /* exec the real QEMU. */
    execv(argv[1], &argv[1]);

    /* execv only returns on failure. */
    perror("podroid-launcher: execv");
    return 127;
}
