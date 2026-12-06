/*
 * ff6_steam.c - steam_api.dll stand-ins. There is no Steam client on Android: the game is told
 * Steam started (SteamAPI_Init) and never needs a restart through Steam. The interface objects
 * are guest objects whose unimplemented vtable slots identify themselves if called.
 * The optional achievement interface records unlocks in the private queue chosen by the launcher.
 *
 * Steam Cloud (ISteamRemoteStorage) is a folder, <game folder>/userdata/cloud: what the game
 * writes there persists like any other save. The launcher handles explicit Steam Cloud transfers.
 */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/stat.h>
#include "guest_alloc.h"
#include "ff6_hle.h"
#include "ff6_boot.h"

#define IFACE_SLOTS 64

static uint32_t make_iface(const char *name) {
    uint32_t *vt = guest_calloc(IFACE_SLOTS, 4);
    for (int i = 0; i < IFACE_SLOTS; i++) {
        char slot[96];
        snprintf(slot, sizeof slot, "steam_api.dll!%s[%d]", name, i);
        vt[i] = hle_resolve_or_stub(strdup(slot));      /* the registry keeps the pointer */
    }
    uint32_t *obj = guest_calloc(4, 4);
    obj[0] = GVA(vt);
    return GVA(obj);
}

#define IFACE(fn, name) static void fn(void) { static uint32_t o; if (!o) o = make_iface(name); RET(o, 0); }
IFACE(st_SteamUser, "ISteamUser")
IFACE(st_SteamUtils, "ISteamUtils")
IFACE(st_SteamRemoteStorage, "ISteamRemoteStorage")

/* FF6 checks the optional interface before reporting achievements. With no local stats
 * provider yet, report it unavailable and let the game continue through its offline path. */
static void st_SteamUserStats(void) {
    const char *setting = getenv("FF6_STEAM_STATS");
    if (getenv("FF6_STEAM_ACHIEVEMENTS_DIR") || (setting && !strcmp(setting, "1"))) {
        static uint32_t obj;
        if (!obj) obj = make_iface("ISteamUserStats");
        RET(obj, 0);
    }
    static int reported;
    if (!reported) {
        ff6_log("Steam stand-in: achievement stats unavailable offline");
        reported = 1;
    }
    RET(0, 0);
}

/* ISteamUserStats012. Only SetAchievement queues a Steam write. Stat calls keep session-local
 * values for the original game's progress checks. The native process never receives credentials. */
static int achievement_marker(char *path, size_t cap, const char *bucket, uint32_t address) {
    const char *root = getenv("FF6_STEAM_ACHIEVEMENTS_DIR");
    if (!root || !address) return 0;
    const char *name = GPTR(address);
    size_t count = strnlen(name, 129);
    if (!count || count > 128) return 0;
    for (size_t i = 0; i < count; i++) {
        char c = name[i];
        if (!(c >= '0' && c <= '9') && !(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z') && c != '_') return 0;
    }
    int len = snprintf(path, cap, "%s/%s/%s", root, bucket, name);
    return len > 0 && (size_t)len < cap;
}

static int achievement_unlocked(uint32_t name) {
    char path[1024];
    return (achievement_marker(path, sizeof path, "unlocked", name) && access(path, F_OK) == 0)
        || (achievement_marker(path, sizeof path, "pending", name) && access(path, F_OK) == 0);
}

static void stats_set_achievement(void) {
    char path[1024];
    if (!achievement_marker(path, sizeof path, "pending", A32(0))) RET(0, 1);
    if (achievement_unlocked(A32(0))) RET(1, 1);
    int fd = open(path, O_CREAT | O_WRONLY | O_EXCL | O_NOFOLLOW, 0600);
    if (fd == -1) RET(errno == EEXIST, 1);
    close(fd);
    RET(1, 1);
}

static void stats_get_achievement(void) {
    if (!A32(0) || !A32(1)) RET(0, 2);
    *(uint8_t *)GPTR(A32(1)) = achievement_unlocked(A32(0));
    RET(1, 2);
}

static void stats_get_achievement_time(void) {
    if (!A32(0) || !A32(1) || !A32(2)) RET(0, 3);
    *(uint8_t *)GPTR(A32(1)) = achievement_unlocked(A32(0));
    *(uint32_t *)GPTR(A32(2)) = 0;
    RET(1, 3);
}

static struct { char name[129]; uint32_t bits; } stats_values[128];
static unsigned stats_count;

static void stats_get_value(void) {
    if (!A32(0) || !A32(1)) RET(0, 2);
    const char *name = GPTR(A32(0));
    for (unsigned i = 0; i < stats_count; i++) {
        if (!strcmp(name, stats_values[i].name)) {
            *(uint32_t *)GPTR(A32(1)) = stats_values[i].bits;
            RET(1, 2);
        }
    }
    *(uint32_t *)GPTR(A32(1)) = 0;
    RET(1, 2);
}

static void stats_set_value(void) {
    if (!A32(0)) RET(0, 2);
    const char *name = GPTR(A32(0));
    size_t len = strnlen(name, sizeof stats_values[0].name);
    if (!len || len == sizeof stats_values[0].name) RET(0, 2);
    unsigned i = 0;
    while (i < stats_count && strcmp(stats_values[i].name, name)) i++;
    if (i >= sizeof stats_values / sizeof *stats_values) RET(0, 2);
    if (i == stats_count) {
        memcpy(stats_values[i].name, name, len + 1);
        stats_count++;
    }
    stats_values[i].bits = A32(1);
    RET(1, 2);
}

static uint32_t stats_received, stats_stored;
static int stats_receive_pending, stats_store_pending;

static void stats_request(void) { stats_receive_pending = 1; RET(1, 0); }
static void stats_store(void) { stats_store_pending = 1; RET(1, 0); }
static void stats_ignore_name(void) { RET(0, 1); }
static void stats_ignore_rate(void) { RET(0, 4); }

static void st_register_callback(void) {
    if (A32(1) == 1101) stats_received = A32(0);        /* UserStatsReceived_t */
    else if (A32(1) == 1102) stats_stored = A32(0);     /* UserStatsStored_t */
    RET(0, 0);
}

static void st_unregister_callback(void) {
    if (stats_received == A32(0)) stats_received = 0;
    if (stats_stored == A32(0)) stats_stored = 0;
    RET(0, 0);
}

static void stats_callback(uint32_t object, int received) {
    /* The callback parameter uses the Windows Steam SDK's eight-byte packing. */
    uint32_t *data = guest_calloc(6, sizeof(uint32_t));
    if (!data) return;
    data[0] = 382900;
    data[2] = 1;                       /* k_EResultOK */
    if (received) {
        uint64_t local_user = 76561197960265729ull;     /* same local identity as su_GetSteamID */
        memcpy(data + 4, &local_user, sizeof local_user);
    }
    uint32_t arg = GVA(data), saved_ecx = g_ecx;
    g_ecx = object;
    hle_call_guest(MEM32(MEM32(object)), 1, &arg);
    g_ecx = saved_ecx;
    guest_free(data);
}

static void st_run_callbacks(void) {
    if (stats_received && stats_receive_pending) {
        stats_receive_pending = 0;
        stats_callback(stats_received, 1);
    }
    if (stats_stored && stats_store_pending) {
        stats_store_pending = 0;
        stats_callback(stats_stored, 0);
    }
    RET(0, 0);
}

/* ISteamUser methods (__thiscall, this = ecx). Slot numbers follow the Steamworks SDK's
 * ISteamUser vtable: 0 GetHSteamUser, 1 BLoggedOn, 2 GetSteamID, ... */
static void su_BLoggedOn(void) { RET(1, 0); }                 /* bool: logged on */
/* CSteamID GetSteamID(): a class returned through a hidden pointer (first stack argument). A
 * fixed individual-account ID in the public universe; the game only needs it stable. */
static void su_GetSteamID(void) {
    uint64_t id = 76561197960265729ull;
    memcpy(GPTR(A32(0)), &id, 8);
    RET(A32(0), 1);
}

/* bool GetUserDataFolder(char *buf, int len): where FF6 keeps its saves and settings (Steam's
 * userdata/<id>/382900/local on PC). Here: <game folder>/userdata. */
static void su_GetUserDataFolder(void) {
    char cwd[768], path[900];
    if (!getcwd(cwd, sizeof cwd)) RET(0, 2);
    snprintf(path, sizeof path, "%s/userdata", cwd);
    mkdir(path, 0755);
    uint32_t len = A32(1);
    if (strlen(path) + 1 > len) RET(0, 2);
    strcpy((char *)GPTR(A32(0)), path);
    ff6_log("Steam stand-in: user data folder %s", path);
    RET(1, 2);
}

/* ISteamUtils::ShowGamepadTextInput returns false when the Big Picture overlay is absent.
 * The game's name-entry screen continues using its own input controls. */
static void utils_ShowGamepadTextInput(void) { RET(0, 5); }

/* ISteamRemoteStorage, interface version 012 (steam_api.dll's), __thiscall: 0 FileWrite,
 * 1 FileRead, 2 FileForget, 3 FileDelete, 4 FileShare, 5 SetSyncPlatforms, 6-9 FileWriteStream*,
 * 10 FileExists, 11 FilePersisted, 12 GetFileSize, 13 GetFileTimestamp, 14 GetSyncPlatforms,
 * 15 GetFileCount, 16 GetFileNameAndSize, 17 GetQuota, 18 IsCloudEnabledForAccount,
 * 19 IsCloudEnabledForApp, 20 SetCloudEnabledForApp. */
static const char *cloud_dir(void) {
    static char dir[900];
    if (!dir[0]) {
        char cwd[768];
        if (!getcwd(cwd, sizeof cwd)) strcpy(cwd, ".");
        snprintf(dir, sizeof dir, "%s/userdata", cwd);
        mkdir(dir, 0755);
        snprintf(dir, sizeof dir, "%s/userdata/cloud", cwd);
        mkdir(dir, 0755);
    }
    return dir;
}
/* A cloud file name -> host path; NULL for names that would leave the folder. */
static const char *cloud_path(uint32_t gname) {
    static char path[1200];
    const char *name = GPTR(gname);
    if (!gname || !*name || strstr(name, "..")) return NULL;
    snprintf(path, sizeof path, "%s/%s", cloud_dir(), name);
    for (char *c = path; *c; c++) if (*c == '\\') *c = '/';
    return path;
}
/* The permissions a plain fopen would give `path`: its current ones if it exists, else
 * 0666 less the process umask (read from /proc, since umask() would change it for every
 * thread). mkstemp creates 0600, which hid the replaced save from the user's file tools. */
static mode_t save_mode(const char *path) {
    struct stat st;
    if (stat(path, &st) == 0) return st.st_mode & 07777;
    unsigned mask = 022;
    FILE *s = fopen("/proc/self/status", "r");
    if (s) {
        char line[128];
        while (fgets(line, sizeof line, s))
            if (sscanf(line, "Umask: %o", &mask) == 1) break;
        fclose(s);
    }
    return 0666 & ~mask;
}
/* FF6_LOG_SAVE=1: the FF6.exe code addresses on the guest stack at each save read or write (its
 * callers, nearest first), to find the game's own save and load routines. */
static void log_callers(const char *what) {
    static int on = -1;
    if (on < 0) { const char *e = getenv("FF6_LOG_SAVE"); on = e && *e == '1'; }
    if (!on) return;
    char line[512];
    int n = snprintf(line, sizeof line, "save trace %s:", what);
    const uint32_t *sp = (const uint32_t *)(uintptr_t)g_esp;
    for (int i = 0, k = 0; i < 512 && k < 20 && n < (int)sizeof line - 12; i++)
        if (sp[i] >= 0x00401000u && sp[i] < 0x00B44000u) { n += snprintf(line + n, sizeof line - n, " %08X", sp[i]); k++; }
    ff6_log("%s", line);
}

static void rs_FileWrite(void) {                              /* (name, data, size) -> bool */
    const char *name = GPTR(A32(0));
    log_callers("write");
    const char *p = cloud_path(A32(0));
    unsigned size = A32(2);
    /* Write beside the current save, then replace it once the full write has
     * succeeded. A failed or interrupted write leaves the prior save intact. */
    char temp[1280];
    int ok = 0;
    if (p && (!size || A32(1)) && size <= INT32_MAX) {
        snprintf(temp, sizeof temp, "%s/.ff6-save-XXXXXX", cloud_dir());
        int fd = mkstemp(temp);
        if (fd >= 0 && fchmod(fd, save_mode(p)) != 0)
            ff6_log("Steam Cloud stand-in: could not set the save's permissions (kept 0600)");
        if (fd >= 0) {
            FILE *f = fdopen(fd, "wb");
            if (f) {
                ok = (!size || fwrite(GPTR(A32(1)), 1, size, f) == size) &&
                     fflush(f) == 0 && fsync(fd) == 0;
                if (fclose(f) != 0) ok = 0;
                if (ok) ok = rename(temp, p) == 0;
            } else close(fd);
            if (!ok) unlink(temp);
        }
    }
    ff6_log("Steam Cloud stand-in: write %s (%u bytes)%s", name ? name : "", size, ok ? "" : " FAILED");
    RET(ok, 3);
}
static void rs_FileRead(void) {                               /* (name, buf, size) -> bytes read */
    const char *p = cloud_path(A32(0));
    log_callers("read");
    FILE *f = p ? fopen(p, "rb") : NULL;
    uint32_t n = f ? (uint32_t)fread(GPTR(A32(1)), 1, A32(2), f) : 0;
    if (f) fclose(f);
    RET(n, 3);
}
static void rs_FileDelete(void) {                             /* (name) -> bool; also FileForget */
    const char *p = cloud_path(A32(0));
    RET(p && unlink(p) == 0, 1);
}
static void rs_FileExists(void) {                             /* (name) -> bool */
    const char *p = cloud_path(A32(0));
    struct stat st;
    int ok = p && stat(p, &st) == 0 && S_ISREG(st.st_mode);
    ff6_log("Steam Cloud stand-in: %s %s", (const char *)GPTR(A32(0)), ok ? "exists" : "does not exist");
    RET(ok, 1);
}
static void rs_GetFileSize(void) {                            /* (name) -> int32 */
    const char *p = cloud_path(A32(0));
    struct stat st;
    RET(p && stat(p, &st) == 0 ? (uint32_t)st.st_size : 0, 1);
}
static void rs_GetFileTimestamp(void) {                       /* (name) -> int64 in edx:eax */
    const char *p = cloud_path(A32(0));
    struct stat st;
    int64_t t = p && stat(p, &st) == 0 ? (int64_t)st.st_mtime : 0;
    g_edx = (uint32_t)((uint64_t)t >> 32);
    RET((uint32_t)t, 1);
}
static void rs_SyncPlatforms(void) { RET(0xFFFFFFFFu, 1); }  /* GetSyncPlatforms: all */
static void rs_true1(void)  { RET(1, 1); }                    /* FilePersisted, FileForget */
static void rs_true2(void)  { RET(1, 2); }                    /* SetSyncPlatforms */
static void rs_true0(void)  { RET(1, 0); }                    /* IsCloudEnabledForAccount/App */
static void rs_void1(void)  { RET(0, 1); }                    /* SetCloudEnabledForApp */
static int cloud_list(int want, char *name, size_t cap, uint32_t *size) {
    DIR *d = opendir(cloud_dir());
    int n = 0;
    struct dirent *e;
    while (d && (e = readdir(d))) {
        if (e->d_name[0] == '.') continue;
        if (n == want && name) {
            char p[1200];
            struct stat st;
            snprintf(p, sizeof p, "%s/%s", cloud_dir(), e->d_name);
            snprintf(name, cap, "%s", e->d_name);
            *size = stat(p, &st) == 0 ? (uint32_t)st.st_size : 0;
        }
        n++;
    }
    if (d) closedir(d);
    return n;
}
static void rs_GetFileCount(void) { RET((uint32_t)cloud_list(-1, NULL, 0, NULL), 0); }
static void rs_GetFileNameAndSize(void) {                     /* (index, int32 *size) -> name */
    static char *buf;
    if (!buf) buf = guest_malloc(260);
    uint32_t size = 0;
    buf[0] = 0;
    cloud_list((int)A32(0), buf, 260, &size);
    if (A32(1)) *(uint32_t *)GPTR(A32(1)) = size;
    RETP(buf, 2);
}
static void rs_GetQuota(void) {                               /* (int32 *total, int32 *avail) */
    if (A32(0)) *(uint32_t *)GPTR(A32(0)) = 100u << 20;
    if (A32(1)) *(uint32_t *)GPTR(A32(1)) = 100u << 20;
    RET(1, 2);
}

static void st_RestartAppIfNecessary(void) { RET(0, 0); }    /* false: keep running */
static void st_Init(void) { ff6_log("Steam stand-in: SteamAPI_Init -> true"); RET(1, 0); }
static void st_nop(void)  { RET(0, 0); }

const win32hle_shim ff6_steam[] = {
    { "SteamAPI_RestartAppIfNecessary", st_RestartAppIfNecessary },
    { "SteamAPI_Init",                  st_Init },
    { "SteamAPI_Shutdown",              st_nop },
    { "SteamAPI_RunCallbacks",          st_run_callbacks },
    { "SteamAPI_RegisterCallback",      st_register_callback },
    { "SteamAPI_UnregisterCallback",    st_unregister_callback },
    { "SteamUser",                      st_SteamUser },
    { "SteamUtils",                     st_SteamUtils },
    { "SteamUserStats",                 st_SteamUserStats },
    { "SteamRemoteStorage",             st_SteamRemoteStorage },
    /* interface slots: registered by name before make_iface asks for them */
    { "steam_api.dll!ISteamUser[1]",    su_BLoggedOn },
    { "steam_api.dll!ISteamUser[2]",    su_GetSteamID },
    { "steam_api.dll!ISteamUser[6]",    su_GetUserDataFolder },
    { "steam_api.dll!ISteamUtils[20]",  utils_ShowGamepadTextInput },
    { "steam_api.dll!ISteamUserStats[0]",  stats_request },
    { "steam_api.dll!ISteamUserStats[1]",  stats_get_value },
    { "steam_api.dll!ISteamUserStats[2]",  stats_get_value },
    { "steam_api.dll!ISteamUserStats[3]",  stats_set_value },
    { "steam_api.dll!ISteamUserStats[4]",  stats_set_value },
    { "steam_api.dll!ISteamUserStats[5]",  stats_ignore_rate },
    { "steam_api.dll!ISteamUserStats[6]",  stats_get_achievement },
    { "steam_api.dll!ISteamUserStats[7]",  stats_set_achievement },
    { "steam_api.dll!ISteamUserStats[8]",  stats_ignore_name },
    { "steam_api.dll!ISteamUserStats[9]",  stats_get_achievement_time },
    { "steam_api.dll!ISteamUserStats[10]", stats_store },
    { "steam_api.dll!ISteamRemoteStorage[0]",  rs_FileWrite },
    { "steam_api.dll!ISteamRemoteStorage[1]",  rs_FileRead },
    { "steam_api.dll!ISteamRemoteStorage[2]",  rs_true1 },
    { "steam_api.dll!ISteamRemoteStorage[3]",  rs_FileDelete },
    { "steam_api.dll!ISteamRemoteStorage[5]",  rs_true2 },
    { "steam_api.dll!ISteamRemoteStorage[10]", rs_FileExists },
    { "steam_api.dll!ISteamRemoteStorage[11]", rs_true1 },
    { "steam_api.dll!ISteamRemoteStorage[12]", rs_GetFileSize },
    { "steam_api.dll!ISteamRemoteStorage[13]", rs_GetFileTimestamp },
    { "steam_api.dll!ISteamRemoteStorage[14]", rs_SyncPlatforms },
    { "steam_api.dll!ISteamRemoteStorage[15]", rs_GetFileCount },
    { "steam_api.dll!ISteamRemoteStorage[16]", rs_GetFileNameAndSize },
    { "steam_api.dll!ISteamRemoteStorage[17]", rs_GetQuota },
    { "steam_api.dll!ISteamRemoteStorage[18]", rs_true0 },
    { "steam_api.dll!ISteamRemoteStorage[19]", rs_true0 },
    { "steam_api.dll!ISteamRemoteStorage[20]", rs_void1 },
    { 0, 0 }
};
