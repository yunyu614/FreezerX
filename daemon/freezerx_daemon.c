// SPDX-License-Identifier: GPL-2.0
/*
 * freezerx_daemon.c — Standalone Root + native eBPF freezer & power telemetry daemon.
 *
 * Features:
 *  - Native eBPF tracepoint/binder/binder_transaction for <1ms synchronous Binder thaw + wake stats
 *  - Triple safety: ONLY manages explicitly exported UIDs, hard-blocks core system apps,
 *    enforces /proc/<pid>/oom_score_adj >= 200 floor, and thaws everything on clean exit
 *  - Social Push-Preserving mode (profile=4 for WeChat/QQ): keeps :push / :MSF alive for
 *    instant notifications while freezing background main & child processes (:appbrand, :tools, :mini)
 *  - Continuous root-level battery power sampling into /data/adb/freezerx/power_samples.csv
 *    so power curves never break even if the UI app is swiped away
 *  - Optional foreground-service watchdog (keep_service_alive=1) to revive notification & overlay
 */
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#include <bpf/bpf.h>
#include <bpf/libbpf.h>

#define BASE_DIR          "/data/adb/freezerx"
#define BPF_OBJ_PATH      BASE_DIR "/freezerx_binder.bpf.o"
#define CFG_PATH          BASE_DIR "/daemon_config.txt"
#define UIDS_PATH         BASE_DIR "/managed_uids.txt"
#define CMD_PATH          BASE_DIR "/cmd.txt"
#define CMD_RUN_PATH      BASE_DIR "/cmd.txt.run"
#define PING_ACK_PATH     BASE_DIR "/ping_ack"
#define SCREEN_STATE_PATH BASE_DIR "/screen_state"
#define STATUS_TMP_PATH   BASE_DIR "/status.json.tmp"
#define STATUS_PATH       BASE_DIR "/status.json"
#define POWER_LOG_PATH    BASE_DIR "/power_samples.csv"
#define POWER_UNIT_PATH   BASE_DIR "/power_unit"
#define LOCK_PATH         BASE_DIR "/daemon.lock"
#define FROZEN_LOG_TMP    BASE_DIR "/frozen_paths.txt.tmp"
#define FROZEN_LOG_PATH   BASE_DIR "/frozen_paths.txt"
#define GAME_UIDS_PATH    BASE_DIR "/game_uids.txt"

#define HARD_MIN_OOM_ADJ  250
#define AGGR_MIN_OOM_ADJ  200
#define MAX_MANAGED       1024
#define MAX_PROCS         2048
#define MAX_GAME_UIDS     256
#define MAX_WAKE_SRC      4

struct binder_wake_event {
    uint32_t target_pid;
    uint32_t target_uid;
    uint32_t from_pid;
    uint32_t code;
    uint8_t  oneway;
    uint8_t  pad[3];
};

/* HostingProfile: 0=FREE, 1=SMART, 2=AGGRESSIVE, 3=ISOLATED, 4=SOCIAL_PUSH */
struct managed_uid {
    int  uid;
    int  profile;
    char pkg[128];
    int64_t bg_since_ms;
    int64_t frozen_since_ms;
    int64_t temp_thaw_until_ms;
    uint32_t wake_count;
    uint32_t blocked_count;
    int last_wake_from_uid;
    int wake_src_uids[MAX_WAKE_SRC];
    uint32_t wake_src_cnt[MAX_WAKE_SRC];
    bool reclaimed_this_freeze;
};

struct proc_entry {
    int uid;
    int pid;
    int oom_adj;
    long rss_kb;
    bool frozen;
    bool keep_push_alive;
    char cg_path[320];
    char cmdline[128];
};

struct daemon_config {
    bool enabled;
    bool dry_run;
    bool charging_relax;
    bool keep_service_alive;
    bool dual_cell;
    int  power_unit_mode; /* 0=auto-lock once, 1=force uA, 2=force mA */
    bool block_chain_wake;
    bool screen_off_deep_sleep;
    bool zram_reclaim;
    bool allow_no_ebpf;
    bool game_focus;
    bool high_temp_extreme;
    bool low_batt_extreme;
    int  low_batt_threshold;
    int  bg_delay_ms;
    int  screen_off_delay_ms;
    int  temp_thaw_ms;
    int  min_oom_adj;
};

static volatile sig_atomic_t g_stop = 0;
static struct daemon_config g_cfg = {
    .enabled = true,
    .dry_run = false,
    .charging_relax = true,
    .keep_service_alive = false,
    .dual_cell = false,
    .power_unit_mode = 0,
    .block_chain_wake = true,
    .screen_off_deep_sleep = true,
    .zram_reclaim = true,
    .allow_no_ebpf = false,
    .game_focus = false,
    .high_temp_extreme = false,
    .low_batt_extreme = false,
    .low_batt_threshold = 20,
    .bg_delay_ms = 3000,
    .screen_off_delay_ms = 1000,
    .temp_thaw_ms = 5000,
    .min_oom_adj = 250,
};

static struct managed_uid g_uids[MAX_MANAGED];
static int g_uid_count = 0;

static struct proc_entry g_procs[MAX_PROCS];
static int g_proc_count = 0;

static int g_game_uids[MAX_GAME_UIDS];
static int g_game_uid_count = 0;
static bool g_game_focus_active = false;
static bool g_auto_extreme_active = false;
static int g_last_temp_dc = 300;
static int g_last_batt_level = 100;

static struct bpf_object *g_bpf_obj = NULL;
static struct bpf_link *g_bpf_link = NULL;
static struct ring_buffer *g_rb = NULL;
static pthread_mutex_t g_state_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_t g_ebpf_thread;
static bool g_ebpf_thread_started = false;
static int g_frozen_map_fd = -1;
static int g_drops_map_fd = -1;
static bool g_ebpf_attached = false;
static char g_ebpf_err[192] = "";
static uint64_t g_ringbuf_drops = 0;
static int g_last_frozen_apps = 0;
static int g_fg_uid = -1;
static uint64_t g_blocked_total = 0;
static int g_reclaim_supported = -1; /* -1=unknown, 0=no, 1=yes */
static bool g_has_pending_freeze = false;
#define MAX_PENDING_RECLAIM 32
static char g_pending_reclaim[MAX_PENDING_RECLAIM][320];
static int g_pending_reclaim_count = 0;
static char g_cg2_mount[128] = "/sys/fs/cgroup";
static bool g_cg2_mount_probed = false;

static void probe_cgroup2_mount(void)
{
    if (g_cg2_mount_probed) return;
    g_cg2_mount_probed = true;
    FILE *f = fopen("/proc/mounts", "r");
    if (!f) return;
    char dev[128], mnt[128], fstype[64], line[512];
    while (fgets(line, sizeof(line), f)) {
        if (sscanf(line, "%127s %127s %63s", dev, mnt, fstype) == 3 &&
            strcmp(fstype, "cgroup2") == 0) {
            snprintf(g_cg2_mount, sizeof(g_cg2_mount), "%s", mnt);
            break;
        }
    }
    fclose(f);
}

static void on_sig(int sig) { (void)sig; g_stop = 1; }

/* Async-signal-safe emergency thaw handler: if daemon crashes, unfreeze all tracked cgroups immediately */
static void on_crash_sig(int sig)
{
    int count = g_proc_count;
    if (count > MAX_PROCS) count = MAX_PROCS;
    for (int i = 0; i < count; i++) {
        if (g_procs[i].cg_path[0] != '\0') {
            int fd = open(g_procs[i].cg_path, O_WRONLY | O_CLOEXEC);
            if (fd >= 0) {
                const char zero = '0';
                ssize_t unused = write(fd, &zero, 1);
                (void)unused;
                close(fd);
            }
        }
    }
    _exit(128 + sig);
}

static int64_t now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    return (int64_t)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL;
}

static int64_t boot_ms(void)
{
    struct timespec ts;
#ifdef CLOCK_BOOTTIME
    if (clock_gettime(CLOCK_BOOTTIME, &ts) == 0) {
        return (int64_t)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL;
    }
#endif
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL;
}

static int64_t mono_ms(void)
{
    return boot_ms();
}

static bool read_file_str(const char *path, char *buf, size_t sz)
{
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = read(fd, buf, sz - 1);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == '\r' || buf[n - 1] == ' '))
        buf[--n] = '\0';
    return true;
}

static bool write_cgroup_freeze(const char *cg_path, bool freeze)
{
    int fd = open(cg_path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) return false;
    const char v = freeze ? '1' : '0';
    ssize_t n = write(fd, &v, 1);
    close(fd);
    return n == 1;
}

static bool thaw_pid_direct(int pid)
{
    probe_cgroup2_mount();
    char path[64], line[512], cg[640];
    snprintf(path, sizeof(path), "/proc/%d/cgroup", pid);
    FILE *f = fopen(path, "r");
    if (!f) return false;
    bool ok = false;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, "0::", 3) != 0) continue;
        line[strcspn(line, "\r\n")] = '\0';
        snprintf(cg, sizeof(cg), "%s%s/cgroup.freeze", g_cg2_mount, line + 3);
        ok = write_cgroup_freeze(cg, false);
        break;
    }
    fclose(f);
    return ok;
}

static int read_proc_uid(int pid)
{
    char path[64], line[256];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    int uid = -1;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, "Uid:", 4) == 0) {
            sscanf(line + 4, "%d", &uid);
            break;
        }
    }
    fclose(f);
    return uid;
}

static int read_proc_oom_adj(int pid)
{
    char path[64], buf[32];
    snprintf(path, sizeof(path), "/proc/%d/oom_score_adj", pid);
    if (!read_file_str(path, buf, sizeof(buf))) return -1000;
    return atoi(buf);
}

/* Read accurate proportional memory (PSS) from /proc/<pid>/smaps_rollup (Android 10+ / Linux 4.14+).
 * Unlike VmRSS (which double-counts shared Zygote/ART/WebView libraries and inflates totals beyond physical RAM),
 * PSS matches Android dumpsys meminfo. Falls back to RssAnon+RssShmem or VmRSS on older kernels. */
static long read_proc_rss_kb(int pid)
{
    char path[64], line[256];
    snprintf(path, sizeof(path), "/proc/%d/smaps_rollup", pid);
    FILE *f = fopen(path, "r");
    if (f) {
        long pss = -1;
        while (fgets(line, sizeof(line), f)) {
            if (strncmp(line, "Pss:", 4) == 0) {
                sscanf(line + 4, "%ld", &pss);
                break;
            }
        }
        fclose(f);
        if (pss >= 0) return pss;
    }

    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    f = fopen(path, "r");
    if (!f) return -1;
    long rss = -1, anon = -1, shmem = -1;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, "VmRSS:", 6) == 0) {
            sscanf(line + 6, "%ld", &rss);
        } else if (strncmp(line, "RssAnon:", 8) == 0) {
            sscanf(line + 8, "%ld", &anon);
        } else if (strncmp(line, "RssShmem:", 9) == 0) {
            sscanf(line + 9, "%ld", &shmem);
        }
    }
    fclose(f);
    if (anon >= 0) return anon + (shmem > 0 ? shmem / 2 : 0);
    return rss;
}

static bool ends_with_icase(const char *s, const char *suffix)
{
    size_t sl = strlen(s), sufl = strlen(suffix);
    if (sl < sufl) return false;
    return strcasecmp(s + sl - sufl, suffix) == 0;
}

static bool is_push_keeper_cmdline(const char *cmd)
{
    /* WeChat :push and QQ :MSF keep instant notifications alive while child/main procs freeze */
    return ends_with_icase(cmd, ":push") ||
           ends_with_icase(cmd, ":MSF") ||
           ends_with_icase(cmd, ":pushservice") ||
           ends_with_icase(cmd, ":daemon");
}

static bool is_charging(void)
{
    char buf[32];
    if (read_file_str("/sys/class/power_supply/battery/status", buf, sizeof(buf))) {
        if (strcasecmp(buf, "Charging") == 0 || strcasecmp(buf, "Full") == 0) return true;
    }
    /* Across HyperOS/ColorOS/OriginOS/OneUI, 80% charge-limit & bypass charging may report
     * "Not charging" or even "Discharging" while USB/AC/wireless power is physically online. */
    static const char *online_paths[] = {
        "/sys/class/power_supply/usb/online",
        "/sys/class/power_supply/wireless/online",
        "/sys/class/power_supply/wls/online",
        "/sys/class/power_supply/ac/online",
        "/sys/class/power_supply/dc/online",
        "/sys/class/power_supply/main/online",
        "/sys/class/power_supply/mains/online",
        "/sys/class/power_supply/pc_port/online",
        "/sys/class/power_supply/charger/online",
        "/sys/class/power_supply/mtk-master-charger/online",
        "/sys/class/power_supply/qcom-smbchg-usb/online",
        "/sys/class/power_supply/usb-pd/online",
    };
    char online[16];
    for (size_t i = 0; i < sizeof(online_paths) / sizeof(online_paths[0]); i++) {
        if (read_file_str(online_paths[i], online, sizeof(online)) && atoi(online) == 1) {
            return true;
        }
    }
    return false;
}

static bool g_cached_screen_on = true;
static int64_t g_last_wakefulness_check = 0;
static int64_t g_last_dumpsys_check = 0;

/* Zero-fork vendor AOD/panel power probe (returns true if authoritative state was read).
 * On OPPO / OnePlus / Realme ColorOS kernels, /sys/kernel/oplus_display/power_status reports:
 *   0 = OFF, 1 = DOZE/LP1 (AOD), 2 = ON, 3 = DOZE_SUSPEND/LP2 (AOD). */
static bool check_vendor_panel_state(bool *out_on)
{
    char buf[32];
    if (read_file_str("/sys/kernel/oplus_display/power_status", buf, sizeof(buf))) {
        int st = atoi(buf);
        if (st == 2) {
            *out_on = true;
            return true;
        }
        if (st == 0 || st == 1 || st == 3) {
            *out_on = false;
            return true;
        }
    }
    return false;
}

static bool check_sysfs_backlight(bool *out_on, int *out_pct)
{
    char buf[32], mbuf[32];
    bool saw_any = false, any_on = false;
    int max_pct = 0;
    DIR *bd = opendir("/sys/class/backlight");
    if (bd) {
        struct dirent *be;
        while ((be = readdir(bd)) != NULL) {
            if (be->d_name[0] == '.') continue;
            char p[256], mp[256];
            snprintf(p, sizeof(p), "/sys/class/backlight/%.180s/brightness", be->d_name);
            if (read_file_str(p, buf, sizeof(buf))) {
                int v = atoi(buf);
                int max_v = 255;
                snprintf(mp, sizeof(mp), "/sys/class/backlight/%.180s/max_brightness", be->d_name);
                if (read_file_str(mp, mbuf, sizeof(mbuf))) {
                    int mv = atoi(mbuf);
                    if (mv > 0) max_v = mv;
                }
                int pct = (v > 0) ? (int)(((long long)v * 100LL) / max_v) : 0;
                if (v > 0 && pct == 0) pct = 1;
                saw_any = true;
                if (pct > max_pct) max_pct = pct;
                if (v > 0) { any_on = true; }
            }
        }
        closedir(bd);
    }
    /* Always scan /sys/class/leds backlight/lcd nodes too so a dummy 0 node in /sys/class/backlight
     * never masks a live panel backlight in /sys/class/leds. */
    if (!any_on) {
        DIR *ld = opendir("/sys/class/leds");
        if (ld) {
            struct dirent *le;
            while ((le = readdir(ld)) != NULL) {
                if (le->d_name[0] == '.') continue;
                if (!strstr(le->d_name, "backlight") && !strstr(le->d_name, "lcd")) continue;
                char p[256], mp[256];
                snprintf(p, sizeof(p), "/sys/class/leds/%.180s/brightness", le->d_name);
                if (read_file_str(p, buf, sizeof(buf))) {
                    int v = atoi(buf);
                    int max_v = 255;
                    snprintf(mp, sizeof(mp), "/sys/class/leds/%.180s/max_brightness", le->d_name);
                    if (read_file_str(mp, mbuf, sizeof(mbuf))) {
                        int mv = atoi(mbuf);
                        if (mv > 0) max_v = mv;
                    }
                    int pct = (v > 0) ? (int)(((long long)v * 100LL) / max_v) : 0;
                    if (v > 0 && pct == 0) pct = 1;
                    saw_any = true;
                    if (pct > max_pct) max_pct = pct;
                    if (v > 0) { any_on = true; }
                }
            }
            closedir(ld);
        }
    }
    if (saw_any) {
        *out_on = any_on;
        if (out_pct) *out_pct = max_pct;
    }
    return saw_any;
}

static bool is_screen_on(void)
{
    int64_t now = mono_ms();
    int check_interval = g_cached_screen_on ? 1500 : 4000;
    if (now - g_last_wakefulness_check < check_interval) {
        return g_cached_screen_on;
    }
    g_last_wakefulness_check = now;

    /* 1. Zero-fork vendor hardware panel power state (distinguishes AOD/LP1/LP2 from ON natively) */
    bool vendor_on = false;
    if (check_vendor_panel_state(&vendor_on)) {
        g_cached_screen_on = vendor_on;
        return vendor_on;
    }

    /* 2. Zero-fork physical backlight fast-path: if ALL backlight/lcd nodes == 0, screen is DEFINITIVELY OFF */
    bool sysfs_on = false;
    int sysfs_pct = 0;
    if (check_sysfs_backlight(&sysfs_on, &sysfs_pct)) {
        if (!sysfs_on) {
            g_cached_screen_on = false;
            return false;
        }
    }

    /* 3. Zero-fork fast path: read authoritative screen state written by PowerMonitor (isInteractive && STATE_ON)
     *    format: "<0|1> <app_pid> [wall_ms]". Require 15s freshness for ON, 30s for OFF. */
    char sbuf[96];
    bool had_fresh_state_file = false;
    if (read_file_str(SCREEN_STATE_PATH, sbuf, sizeof(sbuf))) {
        int st = -1, writer_pid = -1;
        long long ts_ms = 0;
        int n = sscanf(sbuf, "%d %d %lld", &st, &writer_pid, &ts_ms);
        long long max_age = (st == 1) ? 15000LL : 30000LL;
        bool fresh = (n < 3) || (ts_ms > 0 && (now_ms() - ts_ms) <= max_age);
        if (n >= 2 && (st == 0 || st == 1) && writer_pid > 1 && fresh && kill(writer_pid, 0) == 0) {
            had_fresh_state_file = true;
            g_cached_screen_on = (st == 1);
            return g_cached_screen_on;
        }
    }

    /* 4. Universal AOSP dumpsys power/display verification (handles AOD/Dozing accurately across all OEMs). */
    int dumpsys_interval = had_fresh_state_file ? 10000 : 5000;
    if (g_last_dumpsys_check == 0 || now - g_last_dumpsys_check >= dumpsys_interval) {
        g_last_dumpsys_check = now;
        FILE *fp = popen("dumpsys power 2>/dev/null | grep -m1 'mWakefulness='", "r");
        if (fp) {
            char line[256] = {0};
            if (fgets(line, sizeof(line), fp)) {
                pclose(fp);
                if (strstr(line, "Awake")) {
                    g_cached_screen_on = true;
                    return true;
                }
                if (strstr(line, "Asleep") || strstr(line, "Dozing") || strstr(line, "Dreaming")) {
                    g_cached_screen_on = false;
                    return false;
                }
            } else {
                pclose(fp);
            }
        }
        /* Only match global/primary display power state (never generic mState= which can match virtual displays) */
        FILE *dp = popen("dumpsys display 2>/dev/null | grep -m1 -E 'mGlobalDisplayState=|Display Power: state='", "r");
        if (dp) {
            char line[256] = {0};
            if (fgets(line, sizeof(line), dp)) {
                pclose(dp);
                if (strstr(line, "=OFF") || strstr(line, "=DOZE") || strstr(line, "state=OFF") || strstr(line, "state=DOZE")) {
                    g_cached_screen_on = false;
                    return false;
                }
                if (strstr(line, "=ON") || strstr(line, "state=ON")) {
                    g_cached_screen_on = true;
                    return true;
                }
            } else {
                pclose(dp);
            }
        }
    }
    return g_cached_screen_on;
}

static int cmp_managed_uid(const void *a, const void *b)
{
    int ua = ((const struct managed_uid *)a)->uid;
    int ub = ((const struct managed_uid *)b)->uid;
    return (ua > ub) - (ua < ub);
}

static struct managed_uid *find_managed(int uid)
{
    int lo = 0, hi = g_uid_count - 1;
    while (lo <= hi) {
        int mid = lo + (hi - lo) / 2;
        int cur = g_uids[mid].uid;
        if (cur == uid) return &g_uids[mid];
        if (cur < uid) lo = mid + 1;
        else hi = mid - 1;
    }
    return NULL;
}

static bool update_bpf_frozen(int pid, int uid, bool frozen)
{
    if (g_frozen_map_fd < 0) {
        /* Fail-closed: never allow new freezes without eBPF wake protection unless explicitly enabled */
        if (frozen && !g_cfg.allow_no_ebpf) return false;
        return true;
    }
    uint32_t k = (uint32_t)pid;
    if (frozen) {
        uint32_t v = (uint32_t)uid;
        return bpf_map_update_elem(g_frozen_map_fd, &k, &v, BPF_ANY) == 0;
    } else {
        return bpf_map_delete_elem(g_frozen_map_fd, &k) == 0 || errno == ENOENT;
    }
}

/*
 * Safe freeze ordering (Write-Freeze-Verify):
 * 1. Register PID in BPF frozen_pids map BEFORE freezing cgroup.
 * 2. Write cgroup.freeze = 1.
 * 3. Re-verify PID is still present in frozen_pids map: if an eBPF wake callback
 *    removed it in the microsecond window between steps 1 and 2, roll back freeze=0
 *    immediately to prevent orphaned frozen processes without wake protection.
 */
static bool freeze_proc_safe(struct proc_entry *p)
{
    if (!update_bpf_frozen(p->pid, p->uid, true)) {
        return false;
    }
    if (!write_cgroup_freeze(p->cg_path, true)) {
        update_bpf_frozen(p->pid, p->uid, false);
        return false;
    }
    if (g_frozen_map_fd >= 0) {
        uint32_t k = (uint32_t)p->pid;
        uint32_t v = 0;
        if (bpf_map_lookup_elem(g_frozen_map_fd, &k, &v) != 0) {
            write_cgroup_freeze(p->cg_path, false);
            p->frozen = false;
            return false;
        }
    }
    p->frozen = true;
    return true;
}

static int detect_top_app_uid(void)
{
    static const char *paths[] = {
        "/dev/cpuset/top-app/cgroup.procs",
        "/sys/fs/cgroup/cpuset/top-app/cgroup.procs",
        "/sys/fs/cgroup/top-app/cgroup.procs",
        "/dev/cpuctl/top-app/cgroup.procs",
        "/dev/stune/top-app/cgroup.procs",
    };
    for (size_t i = 0; i < sizeof(paths) / sizeof(paths[0]); i++) {
        FILE *f = fopen(paths[i], "r");
        if (!f) continue;
        char line[32];
        int found = -1;
        while (fgets(line, sizeof(line), f)) {
            int pid = atoi(line);
            if (pid <= 0) continue;
            int uid = read_proc_uid(pid);
            if (uid >= 10000 && (uid % 100000) >= 10000) {
                int adj = read_proc_oom_adj(pid);
                /* Exact FOREGROUND_APP_ADJ (0) so SystemUI (-800) or persistent services never hijack fg_uid */
                if (adj == 0) {
                    found = uid;
                }
            }
        }
        fclose(f);
        if (found >= 10000) return found;
    }
    return -1;
}

static bool try_reclaim_cgroup_cold_pages(const char *freeze_path)
{
    if (!g_cfg.zram_reclaim || g_reclaim_supported == 0) return false;
    const char *suffix = "/cgroup.freeze";
    size_t flen = strlen(freeze_path);
    size_t slen = strlen(suffix);
    if (flen <= slen || strcmp(freeze_path + flen - slen, suffix) != 0) return false;

    char reclaim_path[340];
    size_t dir_len = flen - slen;
    if (dir_len + 16 >= sizeof(reclaim_path)) return false;
    memcpy(reclaim_path, freeze_path, dir_len);
    strcpy(reclaim_path + dir_len, "/memory.reclaim");

    int fd = open(reclaim_path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) {
        if (errno == ENOENT || errno == EACCES || errno == ENOTSUP || errno == EINVAL) {
            if (g_reclaim_supported == -1) g_reclaim_supported = 0;
        }
        return false;
    }
    /* Gentle 32 MB cold-page reclaim into ZRAM to avoid stalls */
    const char *amt = "33554432";
    ssize_t n = write(fd, amt, strlen(amt));
    int werr = errno;
    close(fd);
    if (n > 0 || (n < 0 && werr == EAGAIN)) {
        /* EAGAIN means kernel supports memory.reclaim and performed a partial reclaim */
        g_reclaim_supported = 1;
        return true;
    }
    if (werr == ENOENT || werr == EACCES || werr == ENOTSUP || werr == EINVAL) {
        if (g_reclaim_supported == -1) g_reclaim_supported = 0;
    }
    return false;
}

static int on_ebpf_event(void *ctx, void *data, size_t size)
{
    (void)ctx;
    if (size < sizeof(struct binder_wake_event)) return 0;
    const struct binder_wake_event *ev = (const struct binder_wake_event *)data;
    int from_uid = read_proc_uid((int)ev->from_pid);
    bool from_is_app = (from_uid >= 10000 && (from_uid % 100000) >= 10000);

    /* Safety rules:
     * 1. ALWAYS thaw calls from system UIDs (appId < 10000, including secondary-user system UIDs), even if oneway.
     * 2. ALWAYS thaw synchronous (non-oneway) Binder calls so callers never deadlock/ANR.
     * 3. Block oneway (async) wakeups from background third-party apps when global block_chain_wake is enabled
     *    OR when the target UID is in ISOLATED (profile == 3) mode. */
    if (ev->oneway && from_is_app && from_uid != (int)ev->target_uid && from_uid != g_fg_uid) {
        bool should_block = g_cfg.block_chain_wake;
        if (!should_block) {
            pthread_mutex_lock(&g_state_mu);
            struct managed_uid *mt = find_managed((int)ev->target_uid);
            if (mt && mt->profile == 3) should_block = true;
            pthread_mutex_unlock(&g_state_mu);
        }
        if (should_block) {
            int from_adj = read_proc_oom_adj((int)ev->from_pid);
            if (from_adj >= AGGR_MIN_OOM_ADJ) {
                pthread_mutex_lock(&g_state_mu);
                struct managed_uid *mb = find_managed((int)ev->target_uid);
                g_blocked_total++;
                if (mb) mb->blocked_count++;
                pthread_mutex_unlock(&g_state_mu);
                return 0;
            }
        }
    }

    /* Thaw the target PID immediately BEFORE taking g_state_mu for <1ms wake latency */
    bool any_thawed = false;
    bool target_thawed = thaw_pid_direct((int)ev->target_pid);
    bool target_dead = (!target_thawed && kill((pid_t)ev->target_pid, 0) != 0 && errno == ESRCH);
    if (target_thawed || target_dead) {
        update_bpf_frozen((int)ev->target_pid, (int)ev->target_uid, false);
        if (target_thawed) any_thawed = true;
    }

    pthread_mutex_lock(&g_state_mu);
    struct managed_uid *m = find_managed((int)ev->target_uid);
    /* Also thaw sibling processes of the target UID so multi-process apps resume cleanly */
    for (int i = 0; i < g_proc_count; i++) {
        if (g_procs[i].uid == (int)ev->target_uid && g_procs[i].frozen) {
            bool ok = write_cgroup_freeze(g_procs[i].cg_path, false);
            bool dead = (!ok && kill((pid_t)g_procs[i].pid, 0) != 0 && errno == ESRCH);
            if (ok || dead) {
                g_procs[i].frozen = false;
                update_bpf_frozen(g_procs[i].pid, g_procs[i].uid, false);
                if (ok) any_thawed = true;
            }
        }
    }

    if (m && any_thawed) {
        int eff_thaw_ms = g_cfg.temp_thaw_ms;
        if (m->profile == 3) {
            eff_thaw_ms = eff_thaw_ms > 2000 ? 2000 : eff_thaw_ms;
        } else if (m->profile == 2) {
            eff_thaw_ms = eff_thaw_ms > 3000 ? 3000 : eff_thaw_ms;
        }
        m->temp_thaw_until_ms = mono_ms() + eff_thaw_ms;
        m->bg_since_ms = 0;
        m->frozen_since_ms = 0;
        m->reclaimed_this_freeze = false;
        m->wake_count++;
        m->last_wake_from_uid = from_uid;
        if (from_uid >= 0) {
            int slot = -1, min_slot = 0;
            for (int k = 0; k < MAX_WAKE_SRC; k++) {
                if (m->wake_src_cnt[k] > 0 && m->wake_src_uids[k] == from_uid) {
                    slot = k;
                    break;
                }
                if (m->wake_src_cnt[k] == 0 && slot == -1) slot = k;
                if (m->wake_src_cnt[k] < m->wake_src_cnt[min_slot]) min_slot = k;
            }
            if (slot < 0) {
                slot = min_slot;
                m->wake_src_cnt[slot] = 0;
            }
            m->wake_src_uids[slot] = from_uid;
            m->wake_src_cnt[slot]++;
        }
    }
    pthread_mutex_unlock(&g_state_mu);
    return 0;
}

static void *ebpf_wake_thread_fn(void *arg)
{
    (void)arg;
    setpriority(PRIO_PROCESS, 0, -5);
    while (!g_stop && g_rb) {
        ring_buffer__poll(g_rb, 250);
    }
    return NULL;
}

static int libbpf_capture_print(enum libbpf_print_level level, const char *fmt, va_list args)
{
    if (level == LIBBPF_DEBUG) return 0;
    char tmp[180];
    vsnprintf(tmp, sizeof(tmp), fmt, args);
    /* Strip quotes/newlines so g_ebpf_err is JSON-safe */
    for (char *p = tmp; *p; p++) {
        if (*p == '\n' || *p == '\r' || *p == '"' || *p == '\\') *p = ' ';
    }
    if (level == LIBBPF_WARN && tmp[0] != '\0') {
        snprintf(g_ebpf_err, sizeof(g_ebpf_err), "%.180s", tmp);
    }
    fprintf(stderr, "[libbpf] %s\n", tmp);
    return 0;
}

static void init_ebpf(void)
{
    struct rlimit rl = { RLIM_INFINITY, RLIM_INFINITY };
    setrlimit(RLIMIT_MEMLOCK, &rl);

    g_ebpf_err[0] = '\0';
    libbpf_set_print(libbpf_capture_print);
    g_bpf_obj = bpf_object__open_file(BPF_OBJ_PATH, NULL);
    if (!g_bpf_obj) {
        if (!g_ebpf_err[0]) snprintf(g_ebpf_err, sizeof(g_ebpf_err), "open_file failed (errno=%d)", errno);
        return;
    }
    if (bpf_object__load(g_bpf_obj) != 0) {
        struct utsname u;
        int kmaj = 0, kmin = 0;
        if (uname(&u) == 0 && sscanf(u.release, "%d.%d", &kmaj, &kmin) == 2 &&
            (kmaj < 5 || (kmaj == 5 && kmin < 8))) {
            snprintf(g_ebpf_err, sizeof(g_ebpf_err),
                     "kernel %d.%d < 5.8 (eBPF RingBuf requires Linux 5.8+ / GKI)", kmaj, kmin);
        } else if (!g_ebpf_err[0]) {
            snprintf(g_ebpf_err, sizeof(g_ebpf_err), "bpf_load failed (errno=%d)", errno);
        }
        bpf_object__close(g_bpf_obj);
        g_bpf_obj = NULL;
        return;
    }
    struct bpf_program *prog = bpf_object__find_program_by_name(g_bpf_obj, "handle_binder_transaction");
    if (!prog) {
        snprintf(g_ebpf_err, sizeof(g_ebpf_err), "program handle_binder_transaction not found");
        goto fail;
    }
    g_bpf_link = bpf_program__attach(prog);
    if (!g_bpf_link) {
        if (!g_ebpf_err[0]) snprintf(g_ebpf_err, sizeof(g_ebpf_err), "tracepoint attach failed (errno=%d)", errno);
        goto fail;
    }
    g_frozen_map_fd = bpf_object__find_map_fd_by_name(g_bpf_obj, "frozen_pids");
    g_drops_map_fd = bpf_object__find_map_fd_by_name(g_bpf_obj, "ringbuf_drops");
    int rb_fd = bpf_object__find_map_fd_by_name(g_bpf_obj, "wake_events");
    if (g_frozen_map_fd < 0 || rb_fd < 0) {
        snprintf(g_ebpf_err, sizeof(g_ebpf_err), "required bpf maps missing");
        goto fail;
    }
    g_rb = ring_buffer__new(rb_fd, on_ebpf_event, NULL, NULL);
    if (!g_rb) {
        snprintf(g_ebpf_err, sizeof(g_ebpf_err), "ring_buffer__new failed (errno=%d)", errno);
        goto fail;
    }

    g_ebpf_attached = true;
    g_ebpf_err[0] = '\0';
    fprintf(stderr, "[freezerx-daemon] eBPF attached\n");
    fflush(stderr);
    return;

fail:
    if (g_rb) { ring_buffer__free(g_rb); g_rb = NULL; }
    if (g_bpf_link) { bpf_link__destroy(g_bpf_link); g_bpf_link = NULL; }
    if (g_bpf_obj) { bpf_object__close(g_bpf_obj); g_bpf_obj = NULL; }
    g_frozen_map_fd = -1;
    g_drops_map_fd = -1;
    g_ebpf_attached = false;
}

static void load_config(void)
{
    FILE *f = fopen(CFG_PATH, "r");
    if (!f) return;
    char line[256];
    while (fgets(line, sizeof(line), f)) {
        char *eq = strchr(line, '=');
        if (!eq) continue;
        *eq = '\0';
        char *val = eq + 1;
        val[strcspn(val, "\r\n")] = '\0';
        if (strcmp(line, "enabled") == 0) g_cfg.enabled = atoi(val) != 0;
        else if (strcmp(line, "dry_run") == 0) g_cfg.dry_run = atoi(val) != 0;
        else if (strcmp(line, "charging_relax") == 0) g_cfg.charging_relax = atoi(val) != 0;
        else if (strcmp(line, "keep_service_alive") == 0) g_cfg.keep_service_alive = atoi(val) != 0;
        else if (strcmp(line, "dual_cell") == 0) g_cfg.dual_cell = atoi(val) != 0;
        else if (strcmp(line, "power_unit_mode") == 0) {
            int m = atoi(val);
            g_cfg.power_unit_mode = (m >= 0 && m <= 2) ? m : 0;
        }
        else if (strcmp(line, "block_chain_wake") == 0) g_cfg.block_chain_wake = atoi(val) != 0;
        else if (strcmp(line, "screen_off_deep_sleep") == 0) g_cfg.screen_off_deep_sleep = atoi(val) != 0;
        else if (strcmp(line, "zram_reclaim") == 0) g_cfg.zram_reclaim = atoi(val) != 0;
        else if (strcmp(line, "allow_no_ebpf") == 0) g_cfg.allow_no_ebpf = atoi(val) != 0;
        else if (strcmp(line, "game_focus") == 0) g_cfg.game_focus = atoi(val) != 0;
        else if (strcmp(line, "high_temp_extreme") == 0) g_cfg.high_temp_extreme = atoi(val) != 0;
        else if (strcmp(line, "low_batt_extreme") == 0) g_cfg.low_batt_extreme = atoi(val) != 0;
        else if (strcmp(line, "low_batt_threshold") == 0) {
            int t = atoi(val);
            g_cfg.low_batt_threshold = (t >= 5 && t <= 50) ? t : 20;
        }
        else if (strcmp(line, "bg_delay_ms") == 0) g_cfg.bg_delay_ms = atoi(val);
        else if (strcmp(line, "screen_off_delay_ms") == 0) g_cfg.screen_off_delay_ms = atoi(val);
        else if (strcmp(line, "temp_thaw_ms") == 0) g_cfg.temp_thaw_ms = atoi(val);
        else if (strcmp(line, "min_oom_adj") == 0) {
            int v = atoi(val);
            g_cfg.min_oom_adj = v < HARD_MIN_OOM_ADJ ? HARD_MIN_OOM_ADJ : v;
        }
    }
    fclose(f);
}

static void load_managed_uids(void)
{
    FILE *f = fopen(UIDS_PATH, "re");
    if (!f) return;
    static struct managed_uid next[MAX_MANAGED];
    int count = 0;
    char line[256];
    while (fgets(line, sizeof(line), f) && count < MAX_MANAGED) {
        int uid = 0, profile = 1;
        char pkg[128] = {0};
        if (sscanf(line, "%d %d %127s", &uid, &profile, pkg) != 3) continue;
        if (uid < 10000 || (uid % 100000) < 10000) continue;
        if (strcmp(pkg, "com.android.systemui") == 0 || strcmp(pkg, "android") == 0 ||
            strcmp(pkg, "dev.freezerx.app") == 0)
            continue;
        memset(&next[count], 0, sizeof(next[count]));
        next[count].uid = uid;
        next[count].profile = profile;
        snprintf(next[count].pkg, sizeof(next[count].pkg), "%s", pkg);
        struct managed_uid *prev = find_managed(uid);
        if (prev) {
            next[count].bg_since_ms = prev->bg_since_ms;
            next[count].frozen_since_ms = prev->frozen_since_ms;
            next[count].temp_thaw_until_ms = prev->temp_thaw_until_ms;
            next[count].wake_count = prev->wake_count;
            next[count].blocked_count = prev->blocked_count;
            next[count].last_wake_from_uid = prev->last_wake_from_uid;
            memcpy(next[count].wake_src_uids, prev->wake_src_uids, sizeof(prev->wake_src_uids));
            memcpy(next[count].wake_src_cnt, prev->wake_src_cnt, sizeof(prev->wake_src_cnt));
            next[count].reclaimed_this_freeze = prev->reclaimed_this_freeze;
        }
        count++;
    }
    fclose(f);
    if (count > 1) {
        qsort(next, (size_t)count, sizeof(struct managed_uid), cmp_managed_uid);
        /* Deduplicate identical UIDs so status.json never emits duplicate entries */
        int unique = 0;
        for (int i = 0; i < count; i++) {
            if (unique > 0 && next[i].uid == next[unique - 1].uid) continue;
            if (unique != i) next[unique] = next[i];
            unique++;
        }
        count = unique;
    }

    /* Thaw any UIDs that were removed from managed_uids.txt before replacing g_uids */
    for (int i = 0; i < g_uid_count; i++) {
        int old_uid = g_uids[i].uid;
        bool still_present = false;
        int lo = 0, hi = count - 1;
        while (lo <= hi) {
            int mid = lo + (hi - lo) / 2;
            if (next[mid].uid == old_uid) { still_present = true; break; }
            if (next[mid].uid < old_uid) lo = mid + 1;
            else hi = mid - 1;
        }
        if (!still_present) {
            for (int j = 0; j < g_proc_count; j++) {
                if (g_procs[j].uid == old_uid) {
                    if (g_procs[j].frozen) {
                        write_cgroup_freeze(g_procs[j].cg_path, false);
                        g_procs[j].frozen = false;
                    }
                    update_bpf_frozen(g_procs[j].pid, old_uid, false);
                }
            }
        }
    }

    memcpy(g_uids, next, (size_t)count * sizeof(struct managed_uid));
    g_uid_count = count;
}

static bool has_scanned_pid(int pid)
{
    for (int i = 0; i < g_proc_count; i++) {
        if (g_procs[i].pid == pid) return true;
    }
    return false;
}

static void prune_dead_bpf_pids(void)
{
    if (g_frozen_map_fd < 0) return;
    uint32_t key = 0, next_key = 0;
    uint32_t dead_keys[64];
    int dead_cnt = 0;
    bool first = true;
    while (bpf_map_get_next_key(g_frozen_map_fd, first ? NULL : &key, &next_key) == 0) {
        first = false;
        key = next_key;
        if (kill((pid_t)key, 0) != 0 && errno == ESRCH) {
            if (dead_cnt < 64) dead_keys[dead_cnt++] = key;
        }
    }
    for (int i = 0; i < dead_cnt; i++) {
        bpf_map_delete_elem(g_frozen_map_fd, &dead_keys[i]);
    }
}

static void scan_cgroup_root(const char *root)
{
    DIR *d = opendir(root);
    if (!d) return;

    struct dirent *ue;
    while ((ue = readdir(d)) != NULL && g_proc_count < MAX_PROCS) {
        if (strncmp(ue->d_name, "uid_", 4) != 0) continue;
        int uid = atoi(ue->d_name + 4);
        if (uid < 10000) continue;
        struct managed_uid *m = find_managed(uid);
        if (!m) continue;

        char uid_dir[288];
        snprintf(uid_dir, sizeof(uid_dir), "%s/%.64s", root, ue->d_name);
        DIR *pd = opendir(uid_dir);
        if (!pd) continue;

        struct dirent *pe;
        while ((pe = readdir(pd)) != NULL && g_proc_count < MAX_PROCS) {
            if (strncmp(pe->d_name, "pid_", 4) != 0) continue;
            int pid = atoi(pe->d_name + 4);
            if (pid <= 0 || has_scanned_pid(pid)) continue;

            char cg_file[320], frz_buf[8];
            snprintf(cg_file, sizeof(cg_file), "%.240s/%.48s/cgroup.freeze", uid_dir, pe->d_name);
            if (!read_file_str(cg_file, frz_buf, sizeof(frz_buf))) continue;

            int adj = read_proc_oom_adj(pid);
            if (adj <= -1000) continue;

            struct proc_entry *e = &g_procs[g_proc_count++];
            e->uid = uid;
            e->pid = pid;
            e->oom_adj = adj;
            e->rss_kb = read_proc_rss_kb(pid);
            e->frozen = (frz_buf[0] == '1');
            snprintf(e->cg_path, sizeof(e->cg_path), "%s", cg_file);

            /* Re-sync already-frozen managed PIDs into BPF map (recovers after abnormal daemon restart) */
            if (e->frozen && g_frozen_map_fd >= 0) {
                if (!update_bpf_frozen(pid, uid, true)) {
                    /* Map full or update failed: thaw immediately so synchronous Binder cannot deadlock */
                    if (write_cgroup_freeze(e->cg_path, false)) {
                        e->frozen = false;
                    }
                }
            }

            char cmd_path[64];
            snprintf(cmd_path, sizeof(cmd_path), "/proc/%d/cmdline", pid);
            if (!read_file_str(cmd_path, e->cmdline, sizeof(e->cmdline))) e->cmdline[0] = '\0';
            e->keep_push_alive = (m->profile == 4 && is_push_keeper_cmdline(e->cmdline));
        }
        closedir(pd);
    }
    closedir(d);
}

static void scan_proc_cgroup_fallback(void)
{
    DIR *d = opendir("/proc");
    if (!d) return;
    struct dirent *de;
    while ((de = readdir(d)) != NULL && g_proc_count < MAX_PROCS) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        int pid = atoi(de->d_name);
        if (pid <= 1 || has_scanned_pid(pid)) continue;

        char ppath[64];
        snprintf(ppath, sizeof(ppath), "/proc/%d", pid);
        struct stat st;
        if (stat(ppath, &st) != 0) continue;
        int uid = (int)st.st_uid;
        if (uid < 10000 || (uid % 100000) < 10000) continue;
        struct managed_uid *m = find_managed(uid);
        if (!m) continue;

        char cg_proc[64], line[512], cg_file[320], frz_buf[8];
        snprintf(cg_proc, sizeof(cg_proc), "/proc/%d/cgroup", pid);
        FILE *f = fopen(cg_proc, "r");
        if (!f) continue;
        bool got_cg = false;
        while (fgets(line, sizeof(line), f)) {
            if (strncmp(line, "0::", 3) != 0) continue;
            line[strcspn(line, "\r\n")] = '\0';
            if (line[3] == '\0' || strcmp(line + 3, "/") == 0) continue;
            int n = snprintf(cg_file, sizeof(cg_file), "%.120s%.170s/cgroup.freeze", g_cg2_mount, line + 3);
            if (n > 0 && (size_t)n < sizeof(cg_file) && read_file_str(cg_file, frz_buf, sizeof(frz_buf))) {
                got_cg = true;
            }
            break;
        }
        fclose(f);
        if (!got_cg) continue;

        int adj = read_proc_oom_adj(pid);
        if (adj <= -1000) continue;

        struct proc_entry *e = &g_procs[g_proc_count++];
        e->uid = uid;
        e->pid = pid;
        e->oom_adj = adj;
        e->rss_kb = read_proc_rss_kb(pid);
        e->frozen = (frz_buf[0] == '1');
        snprintf(e->cg_path, sizeof(e->cg_path), "%s", cg_file);

        if (e->frozen && g_frozen_map_fd >= 0) {
            if (!update_bpf_frozen(pid, uid, true)) {
                if (write_cgroup_freeze(e->cg_path, false)) e->frozen = false;
            }
        }
        char cmd_path[64];
        snprintf(cmd_path, sizeof(cmd_path), "/proc/%d/cmdline", pid);
        if (!read_file_str(cmd_path, e->cmdline, sizeof(e->cmdline))) e->cmdline[0] = '\0';
        e->keep_push_alive = (m->profile == 4 && is_push_keeper_cmdline(e->cmdline));
    }
    closedir(d);
}

static void scan_cgroup_procs(void)
{
    probe_cgroup2_mount();
    g_proc_count = 0;
    char sub[192];
    static const char *subdirs[] = { "/apps", "/background", "/restricted", "/foreground", "/top-app", "" };
    for (size_t i = 0; i < sizeof(subdirs) / sizeof(subdirs[0]); i++) {
        snprintf(sub, sizeof(sub), "%s%s", g_cg2_mount, subdirs[i]);
        scan_cgroup_root(sub);
    }
    /* Fallback for OEM kernels placing uid/pid cgroups under non-standard subtrees */
    if (g_proc_count == 0 && g_uid_count > 0) {
        scan_proc_cgroup_fallback();
    }
    prune_dead_bpf_pids();
}

static void persist_frozen_paths(void)
{
    FILE *f = fopen(FROZEN_LOG_TMP, "w");
    if (!f) return;
    int cnt = 0;
    for (int i = 0; i < g_proc_count; i++) {
        if (g_procs[i].frozen && g_procs[i].cg_path[0] != '\0') {
            fprintf(f, "%s\n", g_procs[i].cg_path);
            cnt++;
        }
    }
    fclose(f);
    if (cnt > 0) {
        chmod(FROZEN_LOG_TMP, 0644);
        rename(FROZEN_LOG_TMP, FROZEN_LOG_PATH);
    } else {
        unlink(FROZEN_LOG_TMP);
        unlink(FROZEN_LOG_PATH);
    }
}

static void thaw_persisted_frozen_paths(void)
{
    FILE *f = fopen(FROZEN_LOG_PATH, "r");
    if (!f) return;
    char path[384];
    while (fgets(path, sizeof(path), f)) {
        path[strcspn(path, "\r\n")] = '\0';
        if (path[0] != '/') continue;
        write_cgroup_freeze(path, false);
    }
    fclose(f);
    unlink(FROZEN_LOG_PATH);
}

static bool is_manager_app_installed(void)
{
    struct stat st;
    if (stat("/data/user/0/dev.freezerx.app", &st) == 0) return true;
    if (stat("/data/data/dev.freezerx.app", &st) == 0) return true;
    return false;
}

static void thaw_all_managed(void)
{
    scan_cgroup_procs();
    for (int i = 0; i < g_proc_count; i++) {
        if (g_procs[i].frozen) {
            write_cgroup_freeze(g_procs[i].cg_path, false);
            g_procs[i].frozen = false;
        }
        update_bpf_frozen(g_procs[i].pid, g_procs[i].uid, false);
    }
    thaw_persisted_frozen_paths();
    int64_t grace_until = mono_ms() + 60000;
    for (int i = 0; i < g_uid_count; i++) {
        g_uids[i].frozen_since_ms = 0;
        g_uids[i].reclaimed_this_freeze = false;
        g_uids[i].temp_thaw_until_ms = grace_until;
    }
}

static void process_commands(void)
{
    /* Atomic rename prevents losing commands appended while daemon is reading cmd.txt */
    if (rename(CMD_PATH, CMD_RUN_PATH) != 0) return;
    FILE *f = fopen(CMD_RUN_PATH, "r");
    if (!f) {
        unlink(CMD_RUN_PATH);
        return;
    }
    if (g_proc_count == 0) scan_cgroup_procs();
    char line[128];
    while (fgets(line, sizeof(line), f)) {
        int uid = 0;
        long long ping_id = 0;
        if (sscanf(line, "PING %lld", &ping_id) == 1) {
            FILE *pf = fopen(PING_ACK_PATH, "w");
            if (pf) {
                fprintf(pf, "%lld %lld\n", ping_id, (long long)now_ms());
                fclose(pf);
                chmod(PING_ACK_PATH, 0644);
            }
        } else if (strncmp(line, "THAW_ALL", 8) == 0) {
            thaw_all_managed();
        } else if (strncmp(line, "FREEZE_ALL_BG", 13) == 0) {
            int exclude_uid = -1;
            sscanf(line + 13, "%d", &exclude_uid);
            scan_cgroup_procs();
            int fg_now = detect_top_app_uid();
            if (!g_cfg.dry_run) {
                int64_t now_t = mono_ms();
                for (int i = 0; i < g_uid_count; i++) {
                    struct managed_uid *m = &g_uids[i];
                    if (m->profile == 0 || m->uid == fg_now || (exclude_uid > 0 && m->uid == exclude_uid)) continue;
                    m->temp_thaw_until_ms = 0;
                    bool any_frozen = false;
                    for (int j = 0; j < g_proc_count; j++) {
                        if (g_procs[j].uid == m->uid && !g_procs[j].frozen && !g_procs[j].keep_push_alive) {
                            int live_adj = read_proc_oom_adj(g_procs[j].pid);
                            if (live_adj >= HARD_MIN_OOM_ADJ && freeze_proc_safe(&g_procs[j])) {
                                g_procs[j].oom_adj = live_adj;
                                any_frozen = true;
                            }
                        }
                    }
                    if (any_frozen && m->frozen_since_ms == 0) m->frozen_since_ms = now_t;
                }
                persist_frozen_paths();
            }
        } else if (sscanf(line, "THAW %d", &uid) == 1) {
            struct managed_uid *m = find_managed(uid);
            if (m) {
                m->temp_thaw_until_ms = mono_ms() + 60000;
                m->frozen_since_ms = 0;
                m->reclaimed_this_freeze = false;
            }
            for (int i = 0; i < g_proc_count; i++) {
                if (g_procs[i].uid == uid) {
                    if (write_cgroup_freeze(g_procs[i].cg_path, false)) {
                        g_procs[i].frozen = false;
                        update_bpf_frozen(g_procs[i].pid, uid, false);
                    }
                }
            }
        } else if (sscanf(line, "FREEZE %d", &uid) == 1) {
            scan_cgroup_procs();
            int fg_now = detect_top_app_uid();
            struct managed_uid *m = find_managed(uid);
            if (m && m->profile != 0 && uid != fg_now && !g_cfg.dry_run) {
                m->temp_thaw_until_ms = 0;
                bool any_frozen = false;
                for (int i = 0; i < g_proc_count; i++) {
                    if (g_procs[i].uid == uid && !g_procs[i].keep_push_alive) {
                        int live_adj = read_proc_oom_adj(g_procs[i].pid);
                        if (live_adj >= HARD_MIN_OOM_ADJ &&
                            freeze_proc_safe(&g_procs[i])) {
                            g_procs[i].oom_adj = live_adj;
                            any_frozen = true;
                        }
                    }
                }
                if (any_frozen && m->frozen_since_ms == 0) m->frozen_since_ms = mono_ms();
                if (any_frozen) persist_frozen_paths();
            }
        }
    }
    fclose(f);
    unlink(CMD_RUN_PATH);
}

static int g_sysfs_cur_is_ua = -1; /* -1=auto, 1=uA, 0=mA (Oplus/ColorOS/Honor) */
static int g_low_cur_streak = 0;
static int g_high_cur_streak = 0;
static bool g_brand_prefers_ma = false;
static bool g_brand_probed = false;
static bool g_unit_locked = false;

static void persist_power_unit(int is_ua)
{
    FILE *uf = fopen(POWER_UNIT_PATH, "w");
    if (!uf) return;
    fprintf(uf, "%d\n", is_ua ? 1 : 0);
    fclose(uf);
    chmod(POWER_UNIT_PATH, 0644);
}

static void probe_brand_current_unit(void)
{
    if (g_brand_probed) return;
    g_brand_probed = true;
    char ubuf[16];
    if (read_file_str(POWER_UNIT_PATH, ubuf, sizeof(ubuf))) {
        int saved = atoi(ubuf);
        g_sysfs_cur_is_ua = (saved != 0) ? 1 : 0;
        g_unit_locked = true;
        return;
    }
    struct stat st;
    if (stat("/sys/class/oplus_chg", &st) == 0) {
        g_brand_prefers_ma = true;
        g_sysfs_cur_is_ua = 0;
        return;
    }
    FILE *fp = popen("getprop ro.product.brand 2>/dev/null", "r");
    if (fp) {
        char brand[64] = {0};
        if (fgets(brand, sizeof(brand), fp)) {
            if (strcasestr(brand, "oppo") || strcasestr(brand, "oneplus") ||
                strcasestr(brand, "realme") || strcasestr(brand, "oplus") ||
                strcasestr(brand, "honor") || strcasestr(brand, "huawei")) {
                g_brand_prefers_ma = true;
                g_sysfs_cur_is_ua = 0;
            }
        }
        pclose(fp);
    }
}

static void record_power_sample(bool screen_on, bool charging)
{
    probe_brand_current_unit();
    char buf[64];
    int level = read_file_str("/sys/class/power_supply/battery/capacity", buf, sizeof(buf)) ? atoi(buf) : 0;
    long raw_cur = read_file_str("/sys/class/power_supply/battery/current_now", buf, sizeof(buf)) ? atol(buf) : 0;
    long raw_volt = read_file_str("/sys/class/power_supply/battery/voltage_now", buf, sizeof(buf)) ? atol(buf) : 3850000;
    int temp_dc = read_file_str("/sys/class/power_supply/battery/temp", buf, sizeof(buf)) ? atoi(buf) : 300;
    if (temp_dc > 1500) temp_dc /= 100; /* millidegree C kernels -> deci-C */
    else if (temp_dc < -200) temp_dc = 300;
    g_last_temp_dc = temp_dc;
    if (level > 0 && level <= 100) g_last_batt_level = level;

    int volt_mv = (raw_volt > 100000) ? (int)(raw_volt / 1000) : (int)raw_volt;
    long abs_cur = raw_cur < 0 ? -raw_cur : raw_cur;
    if (g_cfg.power_unit_mode == 1) {
        g_sysfs_cur_is_ua = 1;
    } else if (g_cfg.power_unit_mode == 2) {
        g_sysfs_cur_is_ua = 0;
    } else if (!g_unit_locked) {
        long ua_thresh = g_brand_prefers_ma ? 50000L : 35000L;
        int need_high = g_brand_prefers_ma ? 2 : 1;
        if (abs_cur >= ua_thresh || (!charging && abs_cur > 20000L)) {
            g_high_cur_streak++;
            g_low_cur_streak = 0;
            if (g_high_cur_streak >= need_high || abs_cur > 45000L) {
                g_sysfs_cur_is_ua = 1;
                g_unit_locked = true;
                persist_power_unit(1);
            }
        } else {
            g_high_cur_streak = 0;
            if (g_sysfs_cur_is_ua != 0 && !charging && screen_on && abs_cur >= 80 && abs_cur <= 12000) {
                g_low_cur_streak++;
                if (g_low_cur_streak >= 3) {
                    g_sysfs_cur_is_ua = 0;
                    g_unit_locked = true;
                    g_low_cur_streak = 0;
                    persist_power_unit(0);
                }
            } else {
                g_low_cur_streak = 0;
            }
        }
    }
    double ma = (g_sysfs_cur_is_ua == 0) ? (double)abs_cur : ((double)abs_cur / 1000.0);
    int signed_ma = (int)(charging ? -ma : ma);
    int eff_volt_mv = (g_cfg.dual_cell && volt_mv < 6000) ? (volt_mv * 2) : volt_mv;
    int power_mw = (int)((double)signed_ma * ((double)eff_volt_mv / 1000.0));

    long long charge_counter_uah = 0;
    if (read_file_str("/sys/class/power_supply/battery/charge_counter", buf, sizeof(buf))) {
        charge_counter_uah = atoll(buf);
    } else if (read_file_str("/sys/class/power_supply/bms/charge_counter", buf, sizeof(buf))) {
        charge_counter_uah = atoll(buf);
    }
    if (charge_counter_uah < 0) charge_counter_uah = 0;

    FILE *f = fopen(POWER_LOG_PATH, "a");
    if (!f) return;
    int fg_uid_out = screen_on ? g_fg_uid : -1;
    fprintf(f, "%lld,%d,%d,%d,%d,%d,%d,%d,%d,%d,%lld,%lld\n",
            (long long)now_ms(), level, power_mw, signed_ma, volt_mv, temp_dc,
            screen_on ? 1 : 0, charging ? 1 : 0, g_last_frozen_apps, fg_uid_out,
            charge_counter_uah, (long long)boot_ms());
    fclose(f);
    chmod(POWER_LOG_PATH, 0644);

    /* Cap log file size at ~1MB (~20,000+ rows, covers 5+ days of continuous single-source telemetry) */
    struct stat st;
    if (stat(POWER_LOG_PATH, &st) == 0 && st.st_size > 1048576) {
        char tmp_path[128];
        snprintf(tmp_path, sizeof(tmp_path), "%s.trim", POWER_LOG_PATH);
        FILE *in = fopen(POWER_LOG_PATH, "r");
        FILE *out = fopen(tmp_path, "w");
        if (in && out) {
            fseek(in, st.st_size / 2, SEEK_SET);
            char line[256];
            if (fgets(line, sizeof(line), in)) { /* discard partial line */ }
            while (fgets(line, sizeof(line), in)) fputs(line, out);
            fclose(in);
            fclose(out);
            chmod(tmp_path, 0644);
            rename(tmp_path, POWER_LOG_PATH);
        } else {
            if (in) fclose(in);
            if (out) fclose(out);
        }
    }
}

static int find_app_process_pid(const char *pkg_name)
{
    DIR *d = opendir("/proc");
    if (!d) return -1;
    struct dirent *de;
    int found_pid = -1;
    char path[64], cmd[128];
    while ((de = readdir(d)) != NULL) {
        if (!isdigit((unsigned char)de->d_name[0])) continue;
        snprintf(path, sizeof(path), "/proc/%.16s/cmdline", de->d_name);
        if (read_file_str(path, cmd, sizeof(cmd)) && strcmp(cmd, pkg_name) == 0) {
            found_pid = atoi(de->d_name);
            break;
        }
    }
    closedir(d);
    return found_pid;
}

static int64_t g_last_watchdog_launch = 0;

static void check_service_watchdog(void)
{
    if (!is_manager_app_installed()) {
        /* Manager app was uninstalled: thaw everything and stop daemon cleanly */
        g_stop = 1;
        return;
    }
    if (!g_cfg.keep_service_alive) return;
    int app_pid = find_app_process_pid("dev.freezerx.app");
    if (app_pid > 0) {
        /* ColorOS Athena / OriginOS PEM freeze dev.freezerx.app via cgroup.freeze=1 without killing it.
         * Proactively thaw our own UI/service process so micro-capsule & notifications never stall! */
        thaw_pid_direct(app_pid);
        return;
    }
    int64_t now = mono_ms();
    if (now - g_last_watchdog_launch < 60000) return;
    g_last_watchdog_launch = now;
    pid_t p1 = fork();
    if (p1 == 0) {
        pid_t p2 = fork();
        if (p2 == 0) {
            int devnull = open("/dev/null", O_RDWR);
            if (devnull >= 0) {
                dup2(devnull, STDIN_FILENO);
                dup2(devnull, STDOUT_FILENO);
                dup2(devnull, STDERR_FILENO);
                if (devnull > 2) close(devnull);
            }
            execl("/system/bin/sh", "sh", "-c",
                  "am start-foreground-service --user 0 -n dev.freezerx.app/.power.PowerMonitorService",
                  (char *)NULL);
            _exit(127);
        }
        _exit(0);
    } else if (p1 > 0) {
        waitpid(p1, NULL, 0);
    }
}

static int read_first_int(const char **paths, size_t n, int fallback, bool allow_zero)
{
    char buf[64];
    for (size_t i = 0; i < n; i++) {
        if (read_file_str(paths[i], buf, sizeof(buf))) {
            char *end = NULL;
            long v = strtol(buf, &end, 10);
            if (end != buf && (allow_zero ? v >= 0 : v > 0)) return (int)v;
        }
    }
    return fallback;
}

static void load_game_uids(void)
{
    g_game_uid_count = 0;
    FILE *f = fopen(GAME_UIDS_PATH, "re");
    if (!f) return;
    char line[64];
    while (fgets(line, sizeof(line), f) && g_game_uid_count < MAX_GAME_UIDS) {
        int uid = atoi(line);
        if (uid >= 10000) g_game_uids[g_game_uid_count++] = uid;
    }
    fclose(f);
}

static bool is_game_uid(int uid)
{
    if (uid < 10000) return false;
    for (int i = 0; i < g_game_uid_count; i++) {
        if (g_game_uids[i] == uid) return true;
    }
    return false;
}

static void evaluate_and_write_status(bool screen_on, bool charging)
{
    int64_t wall_now = now_ms();
    int64_t now = mono_ms();
    bool pause_by_charge = (charging && g_cfg.charging_relax);

    /* Daemon-side auto-extreme (40.0C align with App; 36.5C hysteresis) */
    static bool s_temp_extreme = false;
    if (!g_cfg.high_temp_extreme) {
        s_temp_extreme = false;
    } else if (g_last_temp_dc >= 400) {
        s_temp_extreme = true;
    } else if (g_last_temp_dc <= 365) {
        s_temp_extreme = false;
    }
    bool batt_trigger = g_cfg.low_batt_extreme && !charging && (g_last_batt_level > 0 && g_last_batt_level <= g_cfg.low_batt_threshold);
    g_auto_extreme_active = (s_temp_extreme || batt_trigger);

    int base_delay_ms = screen_on ? g_cfg.bg_delay_ms : g_cfg.screen_off_delay_ms;
    if (g_auto_extreme_active) {
        int ext = screen_on ? 1500 : 500;
        if (base_delay_ms > ext) base_delay_ms = ext;
    }
    int delay_ms = base_delay_ms;

    static const char *cycle_paths[] = {
        "/sys/class/power_supply/battery/cycle_count",
        "/sys/class/power_supply/bms/cycle_count",
        "/sys/class/power_supply/battery/battery_cycle",
        "/sys/class/power_supply/battery/batt_cycle",
        "/sys/class/oplus_chg/battery/battery_cc",
        "/sys/class/oplus_chg/battery/cycle_count",
        "/sys/class/cms_class/battery_cycle",
        "/sys/class/power_supply/mtk-gauge/cycle_count",
    };
    static const char *full_paths[] = {
        "/sys/class/power_supply/battery/charge_full",
        "/sys/class/power_supply/bms/charge_full",
        "/sys/class/power_supply/battery/fg_fullcapnom",
        "/sys/class/power_supply/battery/battery_fcc",
        "/sys/class/oplus_chg/battery/battery_fcc",
        "/sys/class/power_supply/bms/charge_full_raw",
    };
    static const char *design_paths[] = {
        "/sys/class/power_supply/battery/charge_full_design",
        "/sys/class/power_supply/bms/charge_full_design",
        "/sys/class/power_supply/battery/design_capacity",
    };
    static const char *soh_paths[] = {
        "/sys/class/power_supply/battery/soh",
        "/sys/class/power_supply/bms/soh",
        "/sys/class/power_supply/battery/fg_soh",
        "/sys/class/power_supply/battery/battery_health_percentage",
        "/sys/class/oplus_chg/battery/battery_soh",
        "/sys/class/cms_class/battery_soh",
    };
    int cycle_count = read_first_int(cycle_paths, sizeof(cycle_paths) / sizeof(cycle_paths[0]), -1, true);
    int charge_full = read_first_int(full_paths, sizeof(full_paths) / sizeof(full_paths[0]), -1, false);
    int charge_design = read_first_int(design_paths, sizeof(design_paths) / sizeof(design_paths[0]), -1, false);
    int soh_pct = read_first_int(soh_paths, sizeof(soh_paths) / sizeof(soh_paths[0]), -1, false);

    /* Normalize uAh vs mAh mismatch (e.g. battery_fcc in mAh vs charge_full_design in uAh) */
    if (charge_full > 0 && charge_design > 0) {
        if (charge_full < 100000 && charge_design >= 100000) charge_design /= 1000;
        else if (charge_full >= 100000 && charge_design < 100000) charge_full /= 1000;
    }
    if ((charge_full <= 0 || charge_design <= 0) && soh_pct >= 1 && soh_pct <= 105) {
        /* Synthesize proportional values when OEM only exposes direct SOH % (vivo/MTK/OPPO) */
        charge_full = soh_pct * 50;
        charge_design = 5000;
    }

    FILE *out = fopen(STATUS_TMP_PATH, "w");
    if (!out) return;

    int fg = screen_on ? detect_top_app_uid() : -1;
    g_fg_uid = fg;
    g_has_pending_freeze = false;

    /* Daemon-side Game Focus detection (respects charging_relax / pause_by_charge) */
    bool now_in_game = (g_cfg.game_focus && screen_on && !pause_by_charge && is_game_uid(fg));
    if (now_in_game && !g_game_focus_active && g_cfg.enabled && !g_cfg.dry_run) {
        /* Entered a game: immediately freeze eligible background apps */
        for (int i = 0; i < g_uid_count; i++) {
            struct managed_uid *gm = &g_uids[i];
            if (gm->profile == 0 || gm->uid == fg) continue;
            int g_min_adj = (gm->profile == 2 || gm->profile == 3) ? AGGR_MIN_OOM_ADJ : HARD_MIN_OOM_ADJ;
            for (int j = 0; j < g_proc_count; j++) {
                if (g_procs[j].uid != gm->uid || g_procs[j].frozen || g_procs[j].keep_push_alive) continue;
                int live_adj = read_proc_oom_adj(g_procs[j].pid);
                if (live_adj >= g_min_adj) freeze_proc_safe(&g_procs[j]);
            }
        }
    }
    g_game_focus_active = now_in_game;

    if (g_drops_map_fd >= 0) {
        uint32_t k = 0;
        uint64_t d = 0;
        if (bpf_map_lookup_elem(g_drops_map_fd, &k, &d) == 0) {
            if (d > g_ringbuf_drops) {
                /* Safety fallback: if any wake event was dropped due to ringbuf overflow, thaw all immediately */
                fprintf(stderr, "[freezerx-daemon] ringbuf overflow (+%llu drops), safety thawing all managed cgroups\n",
                        (unsigned long long)(d - g_ringbuf_drops));
                fflush(stderr);
                thaw_all_managed();
            }
            g_ringbuf_drops = d;
        }
    }

    fprintf(out, "{\"ts\":%lld,\"pid\":%d,\"ver\":\"2.4.3\",\"ebpf\":%s,\"ebpfErr\":\"%s\",\"ringbufDrops\":%llu,"
                 "\"dryRun\":%s,\"enabled\":%s,\"screenOn\":%s,\"charging\":%s,\"powerUnitUa\":%s,"
                 "\"gameFocusActive\":%s,\"autoExtremeActive\":%s,"
                 "\"cycleCount\":%d,\"chargeFull\":%d,\"chargeDesign\":%d,"
                 "\"fgUid\":%d,\"blockedWakes\":%llu,\"reclaimSupported\":%s,\"apps\":[",
            (long long)wall_now,
            (int)getpid(),
            g_ebpf_attached ? "true" : "false",
            g_ebpf_err,
            (unsigned long long)g_ringbuf_drops,
            g_cfg.dry_run ? "true" : "false",
            g_cfg.enabled ? "true" : "false",
            screen_on ? "true" : "false",
            charging ? "true" : "false",
            (g_sysfs_cur_is_ua != 0) ? "true" : "false",
            g_game_focus_active ? "true" : "false",
            g_auto_extreme_active ? "true" : "false",
            cycle_count, charge_full, charge_design,
            g_fg_uid, (unsigned long long)g_blocked_total,
            (g_reclaim_supported == 1) ? "true" : "false");

    bool first_app = true;
    int frozen_apps_total = 0;

    for (int i = 0; i < g_uid_count; i++) {
        struct managed_uid *m = &g_uids[i];
        int p_count = 0, target_count = 0, frozen_cnt = 0, min_adj = 1000;
        long total_rss = 0;

        for (int j = 0; j < g_proc_count; j++) {
            if (g_procs[j].uid != m->uid) continue;
            p_count++;
            if (!g_procs[j].keep_push_alive) {
                target_count++;
                if (g_procs[j].oom_adj < min_adj) min_adj = g_procs[j].oom_adj;
            }
            if (g_procs[j].frozen) frozen_cnt++;
            if (g_procs[j].rss_kb > 0) total_rss += g_procs[j].rss_kb;
        }
        if (p_count == 0) {
            m->bg_since_ms = 0;
            m->frozen_since_ms = 0;
            continue;
        }

        const char *state = "ACTIVE";
        /* Differentiate 4 hosting profiles:
         * 0=FREE: exempt
         * 1=SMART: oom_adj >= 250 (preserves audio/nav/download/FGS), global delay
         * 2=AGGRESSIVE: oom_adj >= 200 (also freezes perceptible keep-alive), shorter delay (<=1s bg / 0s off)
         * 3=ISOLATED: oom_adj >= 200, fastest delay (<=500ms bg / 0s off), forced chain-wake block & <=2s thaw
         * 4=SOCIAL_PUSH: keep :push/:MSF alive, freeze heavy children after >=12s */
        int eff_min_adj = (m->profile == 2 || m->profile == 3) ? AGGR_MIN_OOM_ADJ : g_cfg.min_oom_adj;
        int eff_delay_ms = delay_ms;
        if (m->profile == 2) {
            eff_delay_ms = screen_on ? (delay_ms > 1000 ? 1000 : delay_ms) : 0;
        } else if (m->profile == 3) {
            eff_delay_ms = screen_on ? (delay_ms > 500 ? 500 : delay_ms) : 0;
        }
        if (g_game_focus_active && m->uid != fg && m->profile != 0 && m->profile != 4) {
            eff_delay_ms = 0;
        }

        if (!g_cfg.enabled || g_cfg.dry_run || pause_by_charge || m->profile == 0) {
            for (int j = 0; j < g_proc_count; j++) {
                if (g_procs[j].uid == m->uid && g_procs[j].frozen) {
                    if (write_cgroup_freeze(g_procs[j].cg_path, false)) {
                        g_procs[j].frozen = false;
                        update_bpf_frozen(g_procs[j].pid, m->uid, false);
                    }
                }
            }
            frozen_cnt = 0;
            m->bg_since_ms = 0;
            m->frozen_since_ms = 0;
            state = (m->profile == 0) ? "EXEMPTED" : (g_cfg.dry_run && min_adj >= eff_min_adj ? "PENDING_FREEZE" : "ACTIVE");
        } else if (m->profile == 4) {
            /* Social Push-Preserving mode:
             * 1. Whenever the app is in foreground / active call / playing audio (min_adj < 200),
             *    unfreeze ALL processes of the UID immediately so sending messages/media never spins!
             * 2. Once truly in background, wait at least 12s (for message ACKs to finish), then keep
             *    :push / :MSF unfrozen while freezing main & heavy child processes (:tool/:qzone/:appbrand). */
            int social_delay_ms = delay_ms < 12000 ? 12000 : delay_ms;
            if (min_adj < HARD_MIN_OOM_ADJ) {
                for (int j = 0; j < g_proc_count; j++) {
                    if (g_procs[j].uid == m->uid && g_procs[j].frozen) {
                        if (write_cgroup_freeze(g_procs[j].cg_path, false)) {
                            g_procs[j].frozen = false;
                            update_bpf_frozen(g_procs[j].pid, m->uid, false);
                        }
                    }
                }
                frozen_cnt = 0;
                m->bg_since_ms = 0;
                m->frozen_since_ms = 0;
                state = (min_adj <= 0) ? "ACTIVE" : "EXEMPTED";
            } else if (now < m->temp_thaw_until_ms) {
                state = "TEMP_THAWED";
            } else {
                int newly_frozen = 0, eligible = 0;
                for (int j = 0; j < g_proc_count; j++) {
                    if (g_procs[j].uid != m->uid) continue;
                    if (g_procs[j].keep_push_alive || g_procs[j].oom_adj < HARD_MIN_OOM_ADJ) {
                        if (g_procs[j].frozen) {
                            write_cgroup_freeze(g_procs[j].cg_path, false);
                            g_procs[j].frozen = false;
                            update_bpf_frozen(g_procs[j].pid, m->uid, false);
                        }
                        continue;
                    }
                    eligible++;
                    if (g_procs[j].frozen) {
                        newly_frozen++;
                    } else if (!g_cfg.dry_run) {
                        if (m->bg_since_ms == 0) m->bg_since_ms = now;
                        if (now - m->bg_since_ms >= social_delay_ms) {
                            int live_adj = read_proc_oom_adj(g_procs[j].pid);
                            if (live_adj >= HARD_MIN_OOM_ADJ && freeze_proc_safe(&g_procs[j])) {
                                g_procs[j].oom_adj = live_adj;
                                newly_frozen++;
                            }
                        }
                    }
                }
                frozen_cnt = newly_frozen;
                if (eligible == 0) {
                    m->bg_since_ms = 0;
                    m->frozen_since_ms = 0;
                    state = "ACTIVE";
                } else if (newly_frozen > 0) {
                    if (m->frozen_since_ms == 0) m->frozen_since_ms = now;
                    state = "FROZEN";
                    frozen_apps_total++;
                    if (g_cfg.zram_reclaim && !m->reclaimed_this_freeze &&
                        total_rss >= 153600L && (now - m->frozen_since_ms) >= 30000LL) {
                        for (int j = 0; j < g_proc_count && g_pending_reclaim_count < MAX_PENDING_RECLAIM; j++) {
                            if (g_procs[j].uid == m->uid && g_procs[j].frozen && g_procs[j].rss_kb >= 65536L) {
                                snprintf(g_pending_reclaim[g_pending_reclaim_count],
                                         sizeof(g_pending_reclaim[0]), "%s", g_procs[j].cg_path);
                                g_pending_reclaim_count++;
                            }
                        }
                        m->reclaimed_this_freeze = true;
                    }
                } else {
                    state = "PENDING_FREEZE";
                }
            }
        } else if (min_adj < eff_min_adj) {
            for (int j = 0; j < g_proc_count; j++) {
                if (g_procs[j].uid == m->uid && g_procs[j].frozen) {
                    if (write_cgroup_freeze(g_procs[j].cg_path, false)) {
                        g_procs[j].frozen = false;
                        update_bpf_frozen(g_procs[j].pid, m->uid, false);
                    }
                }
            }
            frozen_cnt = 0;
            m->bg_since_ms = 0;
            m->frozen_since_ms = 0;
            state = (min_adj <= 0) ? "ACTIVE" : "EXEMPTED";
        } else if (now < m->temp_thaw_until_ms) {
            state = "TEMP_THAWED";
        } else {
            if (m->bg_since_ms == 0) m->bg_since_ms = now;
            if (frozen_cnt >= target_count && target_count > 0) {
                if (m->frozen_since_ms == 0) m->frozen_since_ms = now;
                state = "FROZEN";
                frozen_apps_total++;
                /* Queue ZRAM cold-page reclaim once per freeze cycle after 30s if RSS >= 150 MB;
                 * executed AFTER releasing g_state_mu so ebpf_wake_thread is never delayed. */
                if (g_cfg.zram_reclaim && !m->reclaimed_this_freeze &&
                    total_rss >= 153600L && (now - m->frozen_since_ms) >= 30000LL) {
                    for (int j = 0; j < g_proc_count && g_pending_reclaim_count < MAX_PENDING_RECLAIM; j++) {
                        if (g_procs[j].uid == m->uid && g_procs[j].frozen && g_procs[j].rss_kb >= 65536L) {
                            snprintf(g_pending_reclaim[g_pending_reclaim_count],
                                     sizeof(g_pending_reclaim[0]), "%s", g_procs[j].cg_path);
                            g_pending_reclaim_count++;
                        }
                    }
                    m->reclaimed_this_freeze = true;
                }
            } else if (now - m->bg_since_ms >= eff_delay_ms) {
                if (g_cfg.dry_run) {
                    state = "PENDING_FREEZE";
                } else {
                    int ok_cnt = 0;
                    for (int j = 0; j < g_proc_count; j++) {
                        if (g_procs[j].uid != m->uid) continue;
                        int live_adj = read_proc_oom_adj(g_procs[j].pid);
                        if (live_adj < eff_min_adj) continue;
                        if (freeze_proc_safe(&g_procs[j])) {
                            g_procs[j].oom_adj = live_adj;
                            ok_cnt++;
                        }
                    }
                    frozen_cnt = ok_cnt;
                    if (ok_cnt == p_count) {
                        m->frozen_since_ms = now;
                        state = "FROZEN";
                        frozen_apps_total++;
                    } else {
                        state = "PENDING_FREEZE";
                    }
                }
            } else {
                state = "PENDING_FREEZE";
            }
        }

        if (strcmp(state, "PENDING_FREEZE") == 0) g_has_pending_freeze = true;
        if (strcmp(state, "FROZEN") != 0) m->reclaimed_this_freeze = false;

        if (!first_app) fputc(',', out);
        first_app = false;
        fprintf(out, "{\"uid\":%d,\"pkg\":\"%s\",\"state\":\"%s\",\"procs\":%d,\"frozen\":%d,"
                     "\"rssKb\":%ld,\"minAdj\":%d,\"wakes\":%u,\"blocked\":%u,\"wakeFromUid\":%d,\"wakeSources\":[",
                m->uid, m->pkg, state, p_count, frozen_cnt, total_rss, min_adj,
                m->wake_count, m->blocked_count, m->last_wake_from_uid);
        bool first_src = true;
        for (int k = 0; k < MAX_WAKE_SRC; k++) {
            if (m->wake_src_cnt[k] == 0) continue;
            if (!first_src) fputc(',', out);
            first_src = false;
            fprintf(out, "{\"u\":%d,\"c\":%u}", m->wake_src_uids[k], m->wake_src_cnt[k]);
        }
        fprintf(out, "]}");
    }

    g_last_frozen_apps = frozen_apps_total;
    fprintf(out, "]}\n");
    fclose(out);
    chmod(STATUS_TMP_PATH, 0644);
    rename(STATUS_TMP_PATH, STATUS_PATH);
    persist_frozen_paths();
}

int main(void)
{
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = on_sig;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0; /* No SA_RESTART so poll() returns immediately on stop signals */
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);

    struct sigaction crash_sa;
    memset(&crash_sa, 0, sizeof(crash_sa));
    crash_sa.sa_handler = on_crash_sig;
    sigemptyset(&crash_sa.sa_mask);
    crash_sa.sa_flags = SA_RESETHAND;
    sigaction(SIGSEGV, &crash_sa, NULL);
    sigaction(SIGABRT, &crash_sa, NULL);
    sigaction(SIGBUS, &crash_sa, NULL);
    sigaction(SIGFPE, &crash_sa, NULL);

    signal(SIGPIPE, SIG_IGN);
    mkdir(BASE_DIR, 0755);

    /* Protect daemon from LMKD / OOM killer */
    {
        int oom_fd = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
        if (oom_fd >= 0) {
            ssize_t ignored = write(oom_fd, "-900", 4);
            (void)ignored;
            close(oom_fd);
        }
    }

    /* Single-instance lock prevents dual-daemon split-brain */
    int lock_fd = open(LOCK_PATH, O_CREAT | O_RDWR, 0644);
    if (lock_fd >= 0) {
        if (flock(lock_fd, LOCK_EX | LOCK_NB) != 0) {
            close(lock_fd);
            return 0;
        }
    }

    /* Unconditionally thaw any cgroups left frozen by a previous killed/crashed daemon */
    thaw_persisted_frozen_paths();
    if (!is_manager_app_installed()) {
        if (lock_fd >= 0) close(lock_fd);
        return 0;
    }

    init_ebpf();
    if (g_rb) {
        if (pthread_create(&g_ebpf_thread, NULL, ebpf_wake_thread_fn, NULL) == 0) {
            g_ebpf_thread_started = true;
        }
    }

    int64_t last_tick = 0;
    int64_t last_power = 0;
    int64_t last_watchdog = 0;
    bool prev_screen_on = is_screen_on();
    bool prev_charging = is_charging();
    while (!g_stop) {
        bool screen_on_hint = is_screen_on();
        bool deep_idle = (!screen_on_hint && g_cfg.screen_off_deep_sleep && !g_has_pending_freeze);
        int poll_ms = deep_idle ? 4000 : (screen_on_hint ? 250 : 1000);
        if (g_ebpf_thread_started) {
            usleep((useconds_t)poll_ms * 1000U);
        } else if (g_rb) {
            ring_buffer__poll(g_rb, poll_ms);
        } else {
            usleep((useconds_t)poll_ms * 1000U);
        }

        pthread_mutex_lock(&g_state_mu);
        process_commands();
        pthread_mutex_unlock(&g_state_mu);

        int64_t now = mono_ms();
        bool screen_on = is_screen_on();
        bool charging = is_charging();
        bool screen_changed = (screen_on != prev_screen_on);
        bool charging_changed = (charging != prev_charging);
        prev_screen_on = screen_on;
        prev_charging = charging;

        int tick_interval = screen_on ? 1000 : (deep_idle ? 15000 : 3000);
        if (screen_changed || charging_changed || now - last_tick >= tick_interval) {
            last_tick = now;
            pthread_mutex_lock(&g_state_mu);
            g_pending_reclaim_count = 0;
            load_config();
            load_managed_uids();
            load_game_uids();
            scan_cgroup_procs();
            evaluate_and_write_status(screen_on, charging);
            int reclaim_n = g_pending_reclaim_count;
            pthread_mutex_unlock(&g_state_mu);
            for (int r = 0; r < reclaim_n; r++) {
                try_reclaim_cgroup_cold_pages(g_pending_reclaim[r]);
            }
        }
        /* Always log exact boundary samples on screen/charging transitions so Deep Sleep never miscredits state */
        if (screen_changed || charging_changed || now - last_power >= (screen_on ? 5000 : 30000)) {
            last_power = now;
            record_power_sample(screen_on, charging);
        }
        int wd_interval = screen_on ? 6000 : 30000;
        if (now - last_watchdog >= wd_interval) {
            last_watchdog = now;
            check_service_watchdog();
        }
    }

    if (g_ebpf_thread_started) {
        pthread_join(g_ebpf_thread, NULL);
        g_ebpf_thread_started = false;
    }
    pthread_mutex_lock(&g_state_mu);
    thaw_all_managed();
    pthread_mutex_unlock(&g_state_mu);
    if (g_rb) ring_buffer__free(g_rb);
    if (g_bpf_link) bpf_link__destroy(g_bpf_link);
    if (g_bpf_obj) bpf_object__close(g_bpf_obj);
    if (lock_fd >= 0) close(lock_fd);
    return 0;
}
