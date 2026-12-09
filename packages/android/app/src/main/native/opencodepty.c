/*
 * OpenCode Android â€” native pseudo-terminal spawner.
 *
 * Android application processes may not exec() binaries from their writable
 * directories, and the bundled JS runtime cannot allocate pseudo-terminals by
 * itself on bionic. This library owns the master descriptors: it allocates a
 * pty, forks, and execs the requested program with the slave side as its
 * terminal, so the engine's PTY layer keeps its usual semantics (streaming,
 * resize, signals).
 *
 * Handle lifetime: spawn() registers an entry, close() removes it and reaps.
 * The table lock is never held across a blocking syscall â€” callers copy the
 * master fd / pid out under the lock and then operate on the copies.
 */
#include <jni.h>

#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#define PTY_INVALID 0L
#define PTY_ERROR (-1L)

typedef struct {
    jlong handle;
    int master;
    pid_t pid;
    int exited; /* set once waitpid() reaped the child */
} entry_t;

static entry_t *table = NULL;
static size_t table_size = 0;
static size_t table_used = 0;
static jlong table_next = 1;
static pthread_mutex_t table_lock = PTHREAD_MUTEX_INITIALIZER;

static int table_lookup(jlong handle, int *master, pid_t *pid, int *exited) {
    int found = 0;
    pthread_mutex_lock(&table_lock);
    for (size_t i = 0; i < table_used; i++) {
        if (table[i].handle == handle) {
            *master = table[i].master;
            *pid = table[i].pid;
            *exited = table[i].exited;
            found = 1;
            break;
        }
    }
    pthread_mutex_unlock(&table_lock);
    return found;
}

static void table_mark_exited(jlong handle) {
    pthread_mutex_lock(&table_lock);
    for (size_t i = 0; i < table_used; i++) {
        if (table[i].handle == handle) {
            table[i].exited = 1;
            break;
        }
    }
    pthread_mutex_unlock(&table_lock);
}

static void table_remove(jlong handle) {
    pthread_mutex_lock(&table_lock);
    for (size_t i = 0; i < table_used; i++) {
        if (table[i].handle == handle) {
            table[i] = table[table_used - 1];
            table_used--;
            break;
        }
    }
    pthread_mutex_unlock(&table_lock);
}

/* Returns a fresh heap copy of `value`, or NULL when unavailable. */
static char *copy_chars(JNIEnv *env, jstring value) {
    if (value == NULL) return NULL;
    const char *chars = (*env)->GetStringUTFChars(env, value, NULL);
    if (chars == NULL) return NULL;
    size_t length = strlen(chars);
    char *copy = malloc(length + 1);
    if (copy != NULL) memcpy(copy, chars, length + 1);
    (*env)->ReleaseStringUTFChars(env, value, chars);
    return copy;
}

static char *copy_element(JNIEnv *env, jobjectArray array, jsize index) {
    jstring item = (jstring)(*env)->GetObjectArrayElement(env, array, index);
    char *copy = copy_chars(env, item);
    if (item != NULL) (*env)->DeleteLocalRef(env, item);
    /* A null element would be a caller bug; keep the spawn alive by substituting
       an empty string so argv/envp stay NULL-terminated and well-formed. */
    if (copy == NULL) {
        copy = malloc(1);
        if (copy != NULL) copy[0] = '\0';
    }
    return copy;
}

static void free_strings(char **strings, size_t count) {
    for (size_t i = 0; strings != NULL && i < count; i++) free(strings[i]);
    free(strings);
}

/* Allocates the pty pair, forks, and execs in the child. On success `*pid_out`
   holds the child pid and the return value is the open master fd; on failure
   the return value is negative and no child was left behind. */
static int spawn_child(
    const char *file,
    char **argv,
    char **envp,
    const char *cwd,
    jint cols,
    jint rows,
    pid_t *pid_out) {
    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0) return -1;
    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        close(master);
        return -1;
    }
    int number = 0;
    char slave_path[32];
    /* bionic's ptsname() builds on TIOCGPTN; the ioctl maps the master to its
       /dev/pts slot directly, which is all this port needs. */
    if (ioctl(master, TIOCGPTN, &number) != 0) {
        close(master);
        return -1;
    }
    snprintf(slave_path, sizeof(slave_path), "/dev/pts/%d", number);

    pid_t pid = fork();
    if (pid < 0) {
        close(master);
        return -1;
    }
    if (pid == 0) {
        int slave = open(slave_path, O_RDWR | O_NOCTTY);
        if (slave < 0) _exit(127);
        setsid();
        ioctl(slave, TIOCSCTTY, (char *)0);
        struct winsize window_size = {
            (unsigned short)(rows > 0 ? rows : 24),
            (unsigned short)(cols > 0 ? cols : 80),
            0,
            0,
        };
        ioctl(slave, TIOCSWINSZ, &window_size);
        dup2(slave, 0);
        dup2(slave, 1);
        dup2(slave, 2);
        if (slave > 2) close(slave);
        close(master);
        if (cwd != NULL && chdir(cwd) != 0) _exit(127);
        execve(file, argv, envp);
        _exit(127);
    }
    *pid_out = pid;
    return master;
}

JNIEXPORT jlong JNICALL Java_ai_opencode_android_OpenCodePtyNative_spawn(
    JNIEnv *env,
    jobject thiz,
    jstring file,
    jobjectArray args,
    jstring cwd,
    jobjectArray env_pairs,
    jint cols,
    jint rows) {
    (void)thiz;
    if (file == NULL || args == NULL || env_pairs == NULL) return PTY_INVALID;

    char *path = copy_chars(env, file);
    char *directory = copy_chars(env, cwd);
    if (path == NULL) {
        free(directory);
        return PTY_INVALID;
    }
    jsize arg_count = (*env)->GetArrayLength(env, args);
    jsize env_count = (*env)->GetArrayLength(env, env_pairs);
    char **argv = malloc((arg_count + 2) * sizeof(char *));
    char **envp = malloc((env_count + 1) * sizeof(char *));
    if (argv == NULL || envp == NULL) {
        free(path);
        free(directory);
        free(argv);
        free(envp);
        return PTY_INVALID;
    }
    argv[0] = path;
    for (jsize i = 0; i < arg_count; i++) {
        argv[i + 1] = copy_element(env, args, i);
    }
    argv[arg_count + 1] = NULL;
    for (jsize i = 0; i < env_count; i++) {
        envp[i] = copy_element(env, env_pairs, i);
    }
    envp[env_count] = NULL;

    pid_t pid = 0;
    int master = spawn_child(path, argv, envp, directory, cols, rows, &pid);
    /* argv[0] aliases path; free_strings releases every argv slot, so path
       must not be freed again here (Scudo aborts on the double free). */
    free_strings(argv, arg_count + 2);
    free_strings(envp, env_count + 1);
    free(directory);
    if (master < 0) return PTY_INVALID;

    pthread_mutex_lock(&table_lock);
    if (table_used == table_size) {
        size_t next = table_size == 0 ? 8 : table_size * 2;
        entry_t *grown = realloc(table, next * sizeof(entry_t));
        if (grown == NULL) {
            pthread_mutex_unlock(&table_lock);
            close(master);
            kill(pid, SIGKILL);
            int ignored = 0;
            while (waitpid(pid, &ignored, 0) < 0 && errno == EINTR) {
            }
            return PTY_INVALID;
        }
        table = grown;
        table_size = next;
    }
    jlong handle = table_next++;
    table[table_used].handle = handle;
    table[table_used].master = master;
    table[table_used].pid = pid;
    table[table_used].exited = 0;
    table_used++;
    pthread_mutex_unlock(&table_lock);

    /* Return 127's waitstatus quickly if exec already failed: the reader sees
       EOF and the broker resets state. */
    return handle;
}

JNIEXPORT jint JNICALL Java_ai_opencode_android_OpenCodePtyNative_read(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jbyteArray buffer) {
    (void)thiz;
    if (buffer == NULL) return -1;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return -1;

    jsize capacity = (*env)->GetArrayLength(env, buffer);
    if (capacity <= 0) return -1;
    /* Read into a heap buffer instead of pinning the Java array across a
       blocking syscall, and retry on EINTR: treating an interrupted read as
       EOF (the previous behaviour) makes the broker end a live terminal
       whenever a signal lands during the read. */
    char *chunk = malloc((size_t)capacity);
    if (chunk == NULL) return -1;
    ssize_t received;
    for (;;) {
        received = read(master, chunk, (size_t)capacity);
        if (received < 0 && errno == EINTR) continue;
        break;
    }
    if (received > 0) {
        (*env)->SetByteArrayRegion(env, buffer, 0, (jsize)received, (const jbyte *)chunk);
        free(chunk);
        return (jint)received;
    }
    free(chunk);
    if (received == 0) return 0;
    /* EIO means the slave closed (child exit); that is EOF for this stream. */
    if (errno == EIO) return 0;
    return -1;
}

JNIEXPORT jint JNICALL Java_ai_opencode_android_OpenCodePtyNative_write(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jbyteArray bytes) {
    (void)thiz;
    if (bytes == NULL) return -1;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return -1;

    jsize length = (*env)->GetArrayLength(env, bytes);
    if (length == 0) return 0;
    jbyte *elements = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (elements == NULL) return -1;

    jint written_total = 0;
    while (written_total < length) {
        ssize_t written = write(master, elements + written_total, (size_t)(length - written_total));
        if (written > 0) {
            written_total += (jint)written;
            continue;
        }
        if (written < 0 && (errno == EINTR)) continue;
        /* The master fd is blocking, so EAGAIN should not occur; if it ever
           does (flags changed elsewhere), return the partial progress
           instead of busy-spinning on a full pty buffer. */
        break;
    }
    (*env)->ReleaseByteArrayElements(env, bytes, elements, JNI_ABORT);
    return written_total > 0 ? written_total : -1;
}

JNIEXPORT void JNICALL Java_ai_opencode_android_OpenCodePtyNative_resize(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jint cols,
    jint rows) {
    (void)env;
    (void)thiz;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return;
    struct winsize window_size = {
        (unsigned short)(rows > 0 ? rows : 24),
        (unsigned short)(cols > 0 ? cols : 80),
        0,
        0,
    };
    ioctl(master, TIOCSWINSZ, &window_size);
}

JNIEXPORT void JNICALL Java_ai_opencode_android_OpenCodePtyNative_kill(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jint signal) {
    (void)env;
    (void)thiz;
    if (signal <= 0) return;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return;
    /* Signal the whole process group: the child was setsid()'d, so its shell
       and grandchildren share the group and a lone pid could survive. */
    kill(-pid, (int)signal);
}

JNIEXPORT jintArray JNICALL Java_ai_opencode_android_OpenCodePtyNative_wait(
    JNIEnv *env,
    jobject thiz,
    jlong handle) {
    (void)thiz;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return NULL;

    if (!exited) {
        int status = 0;
        /* Block until the child terminates; the table lock is not held so the
           reader thread keeps streaming while we wait. Retry on EINTR: the
           previous single call reported "already reaped" (and lost the exit
           status) whenever a signal interrupted the wait. */
        pid_t reaped;
        for (;;) {
            reaped = waitpid(pid, &status, 0);
            if (reaped < 0 && errno == EINTR) continue;
            break;
        }
        if (reaped != pid) {
            /* Already reaped elsewhere (close) or not our child anymore. */
            table_mark_exited(handle);
            return NULL;
        }
        table_mark_exited(handle);

        jint pair[2];
        if (WIFEXITED(status)) {
            pair[0] = WEXITSTATUS(status);
            pair[1] = 0;
        } else if (WIFSIGNALED(status)) {
            pair[0] = 0;
            pair[1] = WTERMSIG(status);
        } else {
            pair[0] = -1;
            pair[1] = 0;
        }
        jintArray result = (*env)->NewIntArray(env, 2);
        if (result == NULL) return NULL;
        (*env)->SetIntArrayRegion(env, result, 0, 2, pair);
        return result;
    }

    /* Already reaped once; the exit state was reported to the caller that
       reaped it, so tell this caller nothing instead of inventing a status. */
    return NULL;
}

JNIEXPORT jint JNICALL Java_ai_opencode_android_OpenCodePtyNative_pid(
    JNIEnv *env,
    jobject thiz,
    jlong handle) {
    (void)env;
    (void)thiz;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return -1;
    return (jint)pid;
}

JNIEXPORT jboolean JNICALL Java_ai_opencode_android_OpenCodePtyNative_isAlive(
    JNIEnv *env,
    jobject thiz,
    jlong handle) {
    (void)env;
    (void)thiz;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return JNI_FALSE;
    if (exited) return JNI_FALSE;
    if (kill(pid, 0) == 0) return JNI_TRUE;
    /* EPERM still implies the process exists; ESRCH means it is gone. */
    if (errno == EPERM) return JNI_TRUE;
    table_mark_exited(handle);
    return JNI_FALSE;
}

JNIEXPORT void JNICALL Java_ai_opencode_android_OpenCodePtyNative_close(
    JNIEnv *env,
    jobject thiz,
    jlong handle) {
    (void)env;
    (void)thiz;
    int master;
    pid_t pid;
    int exited;
    if (!table_lookup(handle, &master, &pid, &exited)) return;
    table_remove(handle);
    if (!exited) {
        kill(-pid, SIGKILL);
        int status = 0;
        /* Reap before removing the entry for good. The previous two WNOHANG
           probes with a 20 ms pause could return while the child was still
           dying, leaving a zombie whose entry was already gone. SIGKILL to
           the group cannot be caught, so a blocking wait (retrying EINTR,
           stopping on ECHILD when the wait thread reaped it first) is
           bounded and correct. */
        for (;;) {
            pid_t reaped = waitpid(pid, &status, 0);
            if (reaped == pid) break;
            if (reaped < 0 && errno == EINTR) continue;
            break;
        }
    }
    close(master);
}
