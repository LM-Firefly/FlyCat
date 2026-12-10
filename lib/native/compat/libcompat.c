/*
 * This file is part of FlyCat.
 *
 * FlyCat is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (c)  YumeYucca 2025 - Present
 * Based on YumeBox by YumeYucca
 *
 */

/*
 * libcompat.so — 仅为非 root（VpnService）启动路径提供的 JNI 原语，别无其他：
 * fork+execve 启动 PIE shell，通过 SOCK_SEQPACKET socketpair 以 CHANNEL=<fd> 传入并发送信号，
 * 每次调用交换一个数据报（可选地经 SCM_RIGHTS 携带描述符——TUN fd 就是这样到达内核的），
 * 并连接内核的 controller socket。SEQPACKET 保持消息边界，因此协议无需分帧。
 * 其余一切由 Kotlin 侧走 mihomo REST API；root 路径经 `su` 启动，从不加载本库。
 */

#include <jni.h>

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

// 不超过该大小的数据报在栈上暂存；更大的回退到 malloc。
#define SCRATCH_SIZE 4096

extern char **environ;

static void throw_io(JNIEnv *env, const char *fmt, ...) {
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    char message[256];
    va_list args;
    va_start(args, fmt);
    vsnprintf(message, sizeof(message), fmt, args);
    va_end(args);
    jclass exception = (*env)->FindClass(env, "java/io/IOException");
    if (exception != NULL) {
        (*env)->ThrowNew(env, exception, message);
    }
}

// ---- NativeProcess ----

static void free_argv(char **argv) {
    if (argv == NULL) {
        return;
    }
    for (char **it = argv; *it != NULL; it++) {
        free(*it);
    }
    free(argv);
}

// argv = [path, args..., NULL]，经 strdup 复制，使其寿命超出 JNI 局部引用，
// 并在 fork 出的子进程中一直有效到 execve。
static char **build_argv(JNIEnv *env, const char *path, jobjectArray args) {
    jsize count = (*env)->GetArrayLength(env, args);
    char **argv = calloc((size_t)count + 2, sizeof(char *));
    if (argv == NULL) {
        return NULL;
    }
    argv[0] = strdup(path);
    if (argv[0] == NULL) {
        free_argv(argv);
        return NULL;
    }
    for (jsize i = 0; i < count; i++) {
        jstring element = (jstring)(*env)->GetObjectArrayElement(env, args, i);
        const char *chars = (*env)->GetStringUTFChars(env, element, NULL);
        if (chars != NULL) {
            argv[i + 1] = strdup(chars);
            (*env)->ReleaseStringUTFChars(env, element, chars);
        }
        (*env)->DeleteLocalRef(env, element);
        // 空洞会让 argv 提前终止，使内核在缺少标志的情况下被悄悄启动。
        if (argv[i + 1] == NULL) {
            free_argv(argv);
            return NULL;
        }
    }
    return argv;
}

// envp = [environ..., "CHANNEL=<fd>", NULL]。条目为借用，直接 free() 即可。
static char **build_envp(char *channel_env) {
    size_t inherited = 0;
    while (environ[inherited] != NULL) {
        inherited++;
    }
    char **envp = calloc(inherited + 2, sizeof(char *));
    if (envp == NULL) {
        return NULL;
    }
    memcpy(envp, environ, inherited * sizeof(char *));
    envp[inherited] = channel_env;
    return envp;
}

// 没有其他地方等待内核子进程——Kotlin 只会对它 SIGKILL——所以没有这个的话它会一直保持
// 僵尸状态直到应用进程死亡。该线程阻塞在 waitpid，子进程退出时随之退出。
static void *reap_child(void *arg) {
    pid_t pid = (pid_t)(intptr_t)arg;
    while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {
        // 重试
    }
    return NULL;
}

static void reap_detached(pid_t pid) {
    pthread_t thread;
    if (pthread_create(&thread, NULL, reap_child, (void *)(intptr_t)pid) == 0) {
        pthread_detach(thread);
    }
}

// err_fd 带 CLOEXEC，因此 execve 成功时会静默关闭它，父进程转而看到 EOF。
static _Noreturn void child_fail(int err_fd) {
    int code = errno;
    (void)write(err_fd, &code, sizeof(code));
    _exit(127);
}

// 交给内核一份干净的 fd 表：关闭除 keep_a/keep_b 之外所有继承的描述符。这里遍历用原始
// getdents64 而非 opendir/readdir，是因为在多线程进程里 fork() 之后调用 malloc 可能因另一个
// JVM 线程恰好持有的 arena 锁而死锁。（close_range 只需一次系统调用，但它在 API 34 之前
// 不在 Android 应用的 seccomp 白名单里。）
static void close_inherited(int keep_a, int keep_b) {
    int dir_fd = open("/proc/self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dir_fd < 0) {
        return;
    }
    __attribute__((aligned(8))) char entries[2048];
    for (;;) {
        long got = syscall(__NR_getdents64, dir_fd, entries, sizeof(entries));
        if (got <= 0) {
            break;
        }
        for (long offset = 0; offset < got;) {
            const void *raw = entries + offset;
            const struct dirent64 *entry = raw;
            offset += entry->d_reclen;

            int fd = 0;
            const char *cursor = entry->d_name;
            for (; *cursor >= '0' && *cursor <= '9'; cursor++) {
                fd = fd * 10 + (*cursor - '0');
            }
            if (cursor == entry->d_name || *cursor != '\0') {
                continue; // "." 和 ".."
            }
            if (fd >= 3 && fd != keep_a && fd != keep_b && fd != dir_fd) {
                close(fd);
            }
        }
    }
    close(dir_fd);
}

// nativeStart 的子进程半段：从此不再访问 JVM，只做 async-signal-safe 的工作。
static _Noreturn void child_exec(const char *path, char **argv, char **envp, const char *workdir,
                                 int channel_fd, int err_fd) {
    int null_fd = open("/dev/null", O_RDWR | O_CLOEXEC);
    if (null_fd < 0 || chdir(workdir) != 0) {
        child_fail(err_fd);
    }

    // stdout/stderr 重定向到 <workdir>/core.log，失败时回退到 /dev/null。
    dup2(null_fd, STDIN_FILENO);
    dup2(null_fd, STDOUT_FILENO);
    dup2(null_fd, STDERR_FILENO);
    int log_fd = open("core.log", O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (log_fd >= 0) {
        dup2(log_fd, STDOUT_FILENO);
        dup2(log_fd, STDERR_FILENO);
        if (log_fd > STDERR_FILENO) {
            close(log_fd);
        }
    }
    if (null_fd > STDERR_FILENO) {
        close(null_fd);
    }

    close_inherited(channel_fd, err_fd);
    execve(path, argv, envp);
    child_fail(err_fd);
}

/*
 * NativeProcess.nativeStart(path, args, workdir) -> int[]{ pid, parentChannelFd }
 * 一条带 CLOEXEC 的自管道把子进程的 errno 传回，因此 exec 前的失败会在此抛出，
 * 而不是返回一个已经死亡的 pid。
 */
JNIEXPORT jintArray JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_NativeProcess_nativeStart(
        JNIEnv *env, jclass clazz, jstring path_value, jobjectArray args_value,
        jstring workdir_value) {
    (void)clazz;
    const char *path = NULL;
    const char *workdir = NULL;
    char **argv = NULL;
    char **envp = NULL;
    int fds[2] = {-1, -1};
    int err[2] = {-1, -1};
    char channel_env[32];
    jintArray result = NULL;

    path = (*env)->GetStringUTFChars(env, path_value, NULL);
    if (path == NULL) {
        goto cleanup;
    }
    workdir = (*env)->GetStringUTFChars(env, workdir_value, NULL);
    if (workdir == NULL) {
        goto cleanup;
    }
    if (access(path, R_OK | X_OK) != 0) {
        throw_io(env, "access %s: %s", path, strerror(errno));
        goto cleanup;
    }
    if (socketpair(AF_UNIX, SOCK_SEQPACKET, 0, fds) < 0) {
        throw_io(env, "socketpair: %s", strerror(errno));
        goto cleanup;
    }
    if (pipe2(err, O_CLOEXEC) < 0) {
        throw_io(env, "pipe2: %s", strerror(errno));
        goto cleanup;
    }

    snprintf(channel_env, sizeof(channel_env), "CHANNEL=%d", fds[1]);
    argv = build_argv(env, path, args_value);
    envp = argv != NULL ? build_envp(channel_env) : NULL;
    if (envp == NULL) {
        throw_io(env, "allocate argv/envp");
        goto cleanup;
    }

    pid_t pid = fork();
    if (pid < 0) {
        throw_io(env, "fork: %s", strerror(errno));
        goto cleanup;
    }
    if (pid == 0) {
        child_exec(path, argv, envp, workdir, fds[1], err[1]);
    }

    // 父进程：丢弃子进程端，然后等待它要么 exec 成功（EOF），要么上报一个 errno。
    close(fds[1]);
    fds[1] = -1;
    close(err[1]);
    err[1] = -1;

    int child_errno = 0;
    ssize_t got;
    while ((got = read(err[0], &child_errno, sizeof(child_errno))) < 0 && errno == EINTR) {
        // 重试
    }
    if (got == (ssize_t)sizeof(child_errno)) {
        // 子进程在 exec 前就死了；回收它以免残留僵尸，然后把原因抛出。
        while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {
            // 重试
        }
        throw_io(env, "exec %s: %s", path, strerror(child_errno));
        goto cleanup;
    }

    reap_detached(pid);

    result = (*env)->NewIntArray(env, 2);
    if (result == NULL) {
        // 没有句柄可交回，就没有任何东西能阻止它：孤儿内核会一直占着 tun。
        kill(pid, SIGKILL);
        goto cleanup;
    }
    jint values[2] = {(jint)pid, (jint)fds[0]};
    (*env)->SetIntArrayRegion(env, result, 0, 2, values);
    fds[0] = -1; // 通道 fd 现在归 Kotlin 所有

cleanup:
    for (int i = 0; i < 2; i++) {
        if (fds[i] >= 0) close(fds[i]);
        if (err[i] >= 0) close(err[i]);
    }
    free_argv(argv);
    free(envp);
    if (workdir != NULL) (*env)->ReleaseStringUTFChars(env, workdir_value, workdir);
    if (path != NULL) (*env)->ReleaseStringUTFChars(env, path_value, path);
    return result;
}

JNIEXPORT void JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_NativeProcess_nativeTerminate(
        JNIEnv *env, jclass clazz, jint pid) {
    (void)env;
    (void)clazz;
    kill((pid_t)pid, SIGTERM);
}

JNIEXPORT void JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_NativeProcess_nativeKill(
        JNIEnv *env, jclass clazz, jint pid) {
    (void)env;
    (void)clazz;
    kill((pid_t)pid, SIGKILL);
}

// ---- Channel —— 每次调用一个数据报；slice 在 Channel.requireSlice 中校验 ----

// 刻意避开 GetByteArrayElements：ART 会复制*整个*数组，因此以 32 KiB 分块流式传输配置
// 会每块都把全部内容重新复制一遍。
static char *scratch_for(JNIEnv *env, jint length, char *scratch, size_t scratch_size) {
    if ((size_t)length <= scratch_size) {
        return scratch;
    }
    char *data = malloc((size_t)length);
    if (data == NULL) {
        throw_io(env, "allocate %d bytes", length);
    }
    return data;
}

/*
 * Channel.nativeReadMessage(fd, buf, off, len, fdHolder) -> 读取的字节数（0 = EOF，-1 = 错误）
 * 对端经 SCM_RIGHTS 附带的描述符落在 fdHolder[0]，否则为 -1。
 */
JNIEXPORT jint JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_Channel_nativeReadMessage(
        JNIEnv *env, jclass clazz, jint fd, jbyteArray buffer, jint offset, jint length,
        jintArray fd_holder) {
    (void)clazz;
    char scratch[SCRATCH_SIZE];
    char *data = scratch_for(env, length, scratch, sizeof(scratch));
    if (data == NULL) {
        return -1;
    }

    struct iovec iov = {.iov_base = data, .iov_len = (size_t)length};
    union {
        struct cmsghdr align;
        char buf[CMSG_SPACE(sizeof(int))];
    } control;

    struct msghdr message;
    memset(&message, 0, sizeof(message));
    message.msg_iov = &iov;
    message.msg_iovlen = 1;
    message.msg_control = control.buf;
    message.msg_controllen = sizeof(control.buf);

    ssize_t count;
    int saved_errno;
    do {
        count = recvmsg(fd, &message, MSG_CMSG_CLOEXEC);
        saved_errno = errno;
    } while (count < 0 && saved_errno == EINTR);

    jint received_fd = -1;
    for (struct cmsghdr *cmsg = CMSG_FIRSTHDR(&message); cmsg != NULL;
         cmsg = CMSG_NXTHDR(&message, cmsg)) {
        if (cmsg->cmsg_level == SOL_SOCKET && cmsg->cmsg_type == SCM_RIGHTS &&
            cmsg->cmsg_len == CMSG_LEN(sizeof(int))) {
            memcpy(&received_fd, CMSG_DATA(cmsg), sizeof(int));
            break;
        }
    }
    if (count > 0) {
        (*env)->SetByteArrayRegion(env, buffer, offset, (jint)count, (const jbyte *)data);
    }
    if (data != scratch) {
        free(data);
    }

    // SEQPACKET 会静默丢弃放不下的内容，MSG_CTRUNC 表示内核关闭了它无法投递的描述符；
    // 两者若被当成成功上报都会破坏协议。
    int truncated = (message.msg_flags & (MSG_TRUNC | MSG_CTRUNC)) != 0;
    // 被拒绝或 EOF 的读取永远不会把描述符交给调用方，因此关闭它而不是泄漏：
    // count <= 0 表示没有消息，truncated 表示消息已被丢弃。
    if ((count <= 0 || truncated) && received_fd >= 0) {
        close(received_fd);
        received_fd = -1;
    }
    (*env)->SetIntArrayRegion(env, fd_holder, 0, 1, &received_fd);

    if (count < 0) {
        throw_io(env, "recvmsg: %s", strerror(saved_errno));
        return -1;
    }
    if (truncated) {
        throw_io(env, "datagram truncated (flags=%#x, %d of %d bytes)", message.msg_flags,
                 (int)count, length);
        return -1;
    }
    return (jint)count;
}

/*
 * Channel.nativeWriteMessage(fd, buf, off, len, attachFd) -> 写入的字节数（-1 = 错误）
 * attachFd >= 0 时经 SCM_RIGHTS 传给对端；-1 表示不带描述符。
 */
JNIEXPORT jint JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_Channel_nativeWriteMessage(
        JNIEnv *env, jclass clazz, jint fd, jbyteArray buffer, jint offset, jint length,
        jint attach_fd) {
    (void)clazz;
    char scratch[SCRATCH_SIZE];
    char *data = scratch_for(env, length, scratch, sizeof(scratch));
    if (data == NULL) {
        return -1;
    }
    (*env)->GetByteArrayRegion(env, buffer, offset, length, (jbyte *)data);
    if ((*env)->ExceptionCheck(env)) {
        if (data != scratch) free(data);
        return -1;
    }

    struct iovec iov = {.iov_base = data, .iov_len = (size_t)length};
    union {
        struct cmsghdr align;
        char buf[CMSG_SPACE(sizeof(int))];
    } control;
    memset(&control, 0, sizeof(control));

    struct msghdr message;
    memset(&message, 0, sizeof(message));
    message.msg_iov = &iov;
    message.msg_iovlen = 1;

    if (attach_fd >= 0) {
        message.msg_control = control.buf;
        message.msg_controllen = sizeof(control.buf);
        struct cmsghdr *cmsg = CMSG_FIRSTHDR(&message);
        cmsg->cmsg_level = SOL_SOCKET;
        cmsg->cmsg_type = SCM_RIGHTS;
        cmsg->cmsg_len = CMSG_LEN(sizeof(int));
        int raw = attach_fd;
        memcpy(CMSG_DATA(cmsg), &raw, sizeof(int));
    }

    ssize_t count;
    int saved_errno;
    do {
        count = sendmsg(fd, &message, MSG_NOSIGNAL);
        saved_errno = errno;
    } while (count < 0 && saved_errno == EINTR);
    if (data != scratch) {
        free(data);
    }

    if (count < 0) {
        throw_io(env, "sendmsg: %s", strerror(saved_errno));
        return -1;
    }
    return (jint)count;
}

JNIEXPORT void JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_Channel_nativeShutdown(
        JNIEnv *env, jclass clazz, jint fd) {
    (void)env;
    (void)clazz;
    shutdown(fd, SHUT_RDWR);
}

// ---- UnixSocket —— mihomo external controller 连接 ----

/*
 * UnixSocket.nativeConnectUnixSocket(path, timeoutMs) -> 已连接的 SOCK_STREAM fd
 * 前导 '@' 表示抽象命名空间；timeoutMs <= 0 为普通阻塞 connect。
 */
JNIEXPORT jint JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_UnixSocket_nativeConnectUnixSocket(
        JNIEnv *env, jclass clazz, jstring path_value, jint timeout_ms) {
    (void)clazz;
    const char *path = (*env)->GetStringUTFChars(env, path_value, NULL);
    if (path == NULL) {
        return -1;
    }

    struct sockaddr_un address;
    memset(&address, 0, sizeof(address));
    address.sun_family = AF_UNIX;
    // 若改为截断，会连到与调用方所求不同的 socket。
    size_t path_len = strlen(path);
    int usable = path_len > 0 && path_len < sizeof(address.sun_path);
    if (usable) {
        memcpy(address.sun_path, path, path_len);
    }
    (*env)->ReleaseStringUTFChars(env, path_value, path);
    if (!usable) {
        throw_io(env, "controller path length %zu out of range", path_len);
        return -1;
    }

    socklen_t address_len = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + path_len + 1);
    if (address.sun_path[0] == '@') {
        // 抽象命名空间：首字节为 NUL，长度中不含末尾的 NUL。
        address.sun_path[0] = '\0';
        address_len--;
    }

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) {
        throw_io(env, "socket: %s", strerror(errno));
        return -1;
    }

    int original_flags = -1;
    if (timeout_ms > 0) {
        original_flags = fcntl(fd, F_GETFL, 0);
        if (original_flags < 0 || fcntl(fd, F_SETFL, original_flags | O_NONBLOCK) < 0) {
            throw_io(env, "fcntl: %s", strerror(errno));
            close(fd);
            return -1;
        }
    }

    int connect_error = 0;
    if (connect(fd, (struct sockaddr *)&address, address_len) < 0) {
        connect_error = errno;
        if (timeout_ms > 0 && connect_error == EINPROGRESS) {
            struct pollfd poll_fd = {.fd = fd, .events = POLLOUT, .revents = 0};
            int poll_result;
            do {
                poll_result = poll(&poll_fd, 1, timeout_ms);
            } while (poll_result < 0 && errno == EINTR);

            if (poll_result == 0) {
                connect_error = ETIMEDOUT;
            } else if (poll_result < 0) {
                connect_error = errno;
            } else {
                socklen_t error_len = sizeof(connect_error);
                if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &connect_error, &error_len) < 0) {
                    connect_error = errno;
                }
            }
        }
    }

    if (original_flags >= 0 && fcntl(fd, F_SETFL, original_flags) < 0 && connect_error == 0) {
        connect_error = errno;
    }
    if (connect_error != 0) {
        throw_io(env, "connect: %s", strerror(connect_error));
        close(fd);
        return -1;
    }
    return fd;
}

JNIEXPORT void JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_UnixSocket_nativeSetSoTimeout(
        JNIEnv *env, jclass clazz, jint fd, jint timeout_ms) {
    (void)clazz;
    struct timeval tv;
    tv.tv_sec = timeout_ms / 1000;
    tv.tv_usec = (timeout_ms % 1000) * 1000;
    if (setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv)) < 0 ||
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv)) < 0) {
        throw_io(env, "setsockopt: %s", strerror(errno));
    }
}

JNIEXPORT jint JNICALL
Java_com_github_lmfirefly_flycat_core_bridge_UnixSocket_nativeGetSoTimeout(
        JNIEnv *env, jclass clazz, jint fd) {
    (void)clazz;
    struct timeval tv;
    socklen_t len = sizeof(tv);
    if (getsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, &len) < 0) {
        throw_io(env, "getsockopt: %s", strerror(errno));
        return -1;
    }
    return (jint)(tv.tv_sec * 1000 + tv.tv_usec / 1000);
}
