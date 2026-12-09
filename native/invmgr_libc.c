/*
 * InvMgr Android host layer: three C library names Android 5.0 and 6.0 do not have.
 *
 * The app's native library, libsubstrate.so (the app's Java compiled ahead of time, with the C
 * parts of the Java class library, JavaFX and this folder's C), needs three names from Android's C
 * library, libc, that older Android lacks: stdout and stderr, which libc has from Android 6.0, and
 * getgrgid_r, which it has from Android 7.0. Android looks up every name a library needs when it
 * opens it, and refuses the whole library if one is missing, so without these the app stopped at
 * launch on Android 5 and 6 (cannot locate symbol "getgrgid_r", on an Android 6.0 emulator,
 * 2026-11-21).
 *
 * The names come from the static Java class library Gluon builds for Android (getgrgid_r from its
 * file-system code, stdout and stderr from its error messages), and from this folder's own C, which
 * Substrate compiles for the newest Android. Defined here, inside the library, they never have to
 * come from libc. All three are hidden: they are not exported, so nothing outside this library sees
 * them and libc's own stay libc's.
 *
 * stdio.h and grp.h are left out on purpose: they declare these names themselves, exported.
 */
#include <bits/struct_file.h>
#include <dlfcn.h>
#include <errno.h>
#include <stddef.h>
#include <sys/types.h>

/*
 * stdout and stderr are libc's own streams, the second and third entries of its __sF array. Until
 * Android 6.0 that array was the only way to reach them (stdio.h defined stdout as &__sF[1]); from
 * 6.0 libc also exports stdout and stderr, pointing at the same two entries, and keeps __sF for
 * programs built before then. So these are the very same streams on every Android from 5.0 on.
 * Checked on the Android 6.0 and 16 emulators, 2026-11-21: libc's stdout is __sF + 152 bytes,
 * its stderr __sF + 304, and a FILE is 152 bytes.
 */
extern struct __sFILE __sF[];

__attribute__((visibility("hidden"))) struct __sFILE *stdout = &__sF[1];
__attribute__((visibility("hidden"))) struct __sFILE *stderr = &__sF[2];

/*
 * getgrgid_r finds a user group by its number. The Java class library calls it to name the group a
 * file belongs to, which this app never asks for. Where libc has it, from Android 7.0, the call goes
 * to libc's; dlsym cannot return this one, which is hidden. Before 7.0 the answer is "not
 * supported", which the class library turns into an exception.
 */
struct group;

__attribute__((visibility("hidden")))
int getgrgid_r(gid_t gid, struct group *group, char *buffer, size_t size, struct group **result)
{
    int (*libc_getgrgid_r)(gid_t, struct group *, char *, size_t, struct group **);
    // A function's address arrives as a plain pointer. Copying it through the pointer's own
    // storage, rather than casting, is the conversion POSIX itself recommends for dlsym.
    *(void **) &libc_getgrgid_r = dlsym(RTLD_DEFAULT, "getgrgid_r");
    if (libc_getgrgid_r != NULL) {
        return libc_getgrgid_r(gid, group, buffer, size, result);
    }
    *result = NULL;
    errno = ENOSYS;
    return ENOSYS;
}
