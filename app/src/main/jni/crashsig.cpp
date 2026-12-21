#include <jni.h>
#include <android/log.h>
#include <signal.h>
#include <unwind.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <stdio.h>
#include <time.h>
#include <sys/syscall.h>
#include <sys/types.h>

static char g_log_path[512];
static char g_alt_stack[256 * 1024];
static volatile sig_atomic_t g_handling = 0;

static void write_raw(int fd, const char* s) {
    if (!s) return;
    size_t len = strlen(s);
    while (len > 0) {
        ssize_t n = write(fd, s, len);
        if (n <= 0) break;
        s += n;
        len -= (size_t) n;
    }
}

static void write_hex(int fd, unsigned long long v) {
    char buf[24];
    int i = 0;
    buf[i++] = '0';
    buf[i++] = 'x';
    char tmp[20];
    int j = 0;
    if (v == 0) tmp[j++] = '0';
    while (v > 0) {
        unsigned d = (unsigned) (v & 0xF);
        tmp[j++] = (char) (d < 10 ? ('0' + d) : ('a' + d - 10));
        v >>= 4;
    }
    while (j > 0) buf[i++] = tmp[--j];
    buf[i] = 0;
    write_raw(fd, buf);
}

static void write_dec(int fd, long long v) {
    char buf[32];
    int i = 30;
    buf[31] = 0;
    unsigned long long u;
    if (v < 0) {
        write_raw(fd, "-");
        u = (unsigned long long) (-v);
    } else {
        u = (unsigned long long) v;
    }
    if (u == 0) buf[i--] = '0';
    while (u > 0) {
        buf[i--] = (char) ('0' + (u % 10));
        u /= 10;
    }
    write_raw(fd, buf + i + 1);
}

struct BtState {
    int fd;
    int count;
    int max;
};

static _Unwind_Reason_Code unwind_cb(struct _Unwind_Context* ctx, void* arg) {
    BtState* st = (BtState*) arg;
    if (st->count >= st->max) return _URC_END_OF_STACK;
    uintptr_t pc = (uintptr_t) _Unwind_GetIP(ctx);
    if (pc == 0) return _URC_NO_REASON;

    Dl_info info;
    memset(&info, 0, sizeof(info));
    int ok = dladdr((void*) pc, &info);
    write_raw(st->fd, "  #");
    write_dec(st->fd, st->count);
    write_raw(st->fd, " pc=");
    write_hex(st->fd, (unsigned long long) pc);
    if (ok && info.dli_fname) {
        write_raw(st->fd, " in ");
        write_raw(st->fd, info.dli_fname);
        if (info.dli_fbase) {
            write_raw(st->fd, "+");
            write_hex(st->fd, (unsigned long long) (pc - (uintptr_t) info.dli_fbase));
        }
        if (info.dli_sname) {
            write_raw(st->fd, " (");
            write_raw(st->fd, info.dli_sname);
            write_raw(st->fd, ")");
        }
    }
    write_raw(st->fd, "\n");
    st->count++;
    return _URC_NO_REASON;
}

static const char* sig_name(int sig) {
    switch (sig) {
        case SIGABRT: return "SIGABRT";
        case SIGSEGV: return "SIGSEGV";
        case SIGBUS: return "SIGBUS";
        case SIGILL: return "SIGILL";
        case SIGFPE: return "SIGFPE";
        case SIGTRAP: return "SIGTRAP";
        default: return "SIG";
    }
}

static void crash_handler(int sig, siginfo_t* info, void* uctx) {
    (void) uctx;
    if (g_handling) {
        signal(sig, SIG_DFL);
        syscall(SYS_tgkill, getpid(), (pid_t) syscall(SYS_gettid), sig);
        _exit(128 + sig);
    }
    g_handling = 1;

    int fd = open(g_log_path, O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (fd >= 0) {
        time_t now = time(NULL);
        char tbuf[64];
        struct tm tmv;
        if (gmtime_r(&now, &tmv)) {
            strftime(tbuf, sizeof(tbuf), "%Y-%m-%d %H:%M:%S", &tmv);
        } else {
            tbuf[0] = 0;
        }
        write_raw(fd, "\n==== native crash signal=");
        write_raw(fd, sig_name(sig));
        write_raw(fd, "(");
        write_dec(fd, sig);
        write_raw(fd, ") pid=");
        write_dec(fd, getpid());
        write_raw(fd, " tid=");
        write_dec(fd, (long long) syscall(SYS_gettid));
        write_raw(fd, " time=");
        write_raw(fd, tbuf);
        write_raw(fd, " UTC ====\n");
        if (info != NULL) {
            write_raw(fd, "si_code=");
            write_dec(fd, info->si_code);
            write_raw(fd, " fault_addr=");
            write_hex(fd, (unsigned long long) (uintptr_t) info->si_addr);
            write_raw(fd, "\n");
        }
        write_raw(fd, "backtrace:\n");
        BtState st = { fd, 0, 90 };
        _Unwind_Backtrace(unwind_cb, &st);
        write_raw(fd, "==== end native crash ====\n");
        fsync(fd);
        close(fd);
    }

    if (sig == SIGABRT) {
        // Returning lets bionic's abort() re-raise SIGABRT with the default handler,
        // so the system tombstone still records the original abort stack.
        return;
    }

    signal(sig, SIG_DFL);
    syscall(SYS_tgkill, getpid(), (pid_t) syscall(SYS_gettid), sig);
    _exit(128 + sig);
}

static void install_one(int sig) {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = crash_handler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESETHAND;
    sigemptyset(&sa.sa_mask);
    sigaction(sig, &sa, NULL);
}

extern "C" JNIEXPORT void JNICALL
Java_com_fongmi_android_tv_utils_NativeCrashGuard_nativeInstall(JNIEnv* env, jclass clazz, jstring jpath) {
    (void) clazz;
    if (jpath == NULL) return;
    const char* path = env->GetStringUTFChars(jpath, NULL);
    if (path == NULL) return;
    strncpy(g_log_path, path, sizeof(g_log_path) - 1);
    g_log_path[sizeof(g_log_path) - 1] = 0;
    env->ReleaseStringUTFChars(jpath, path);

    stack_t ss;
    memset(&ss, 0, sizeof(ss));
    ss.ss_sp = g_alt_stack;
    ss.ss_size = sizeof(g_alt_stack);
    ss.ss_flags = 0;
    sigaltstack(&ss, NULL);

    install_one(SIGABRT);
    install_one(SIGSEGV);
    install_one(SIGBUS);
    install_one(SIGILL);
    install_one(SIGFPE);
    install_one(SIGTRAP);
}