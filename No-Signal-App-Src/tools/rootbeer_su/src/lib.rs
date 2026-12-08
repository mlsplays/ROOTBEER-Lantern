// rootbeer_su — LD_PRELOAD shim for Magisk's su prompt FIFO.
//
// The CVE-2026-98260 root child has uid 0 but no CAP_CHOWN, so Magisk's
// app_request() fails at:
//
//     lchown("/debug_ramdisk/.magisk/su_request_<pid>", mgr_uid, mgr_uid)
//
// and silently rejects every new su request. The FIFO is created 0600 root,
// so the manager cannot answer it even if the chown were ignored.
//
// This shim intercepts only paths containing "su_request_": it makes that
// FIFO mode 0666 and reports success, leaving the pending prompt usable by
// the manager app. Every other lchown/chown/setxattr is passed through
// unchanged, so other Magisk and app_process behaviour is untouched.
//
// It is loaded into magiskd via LD_PRELOAD when the payload starts the
// daemon. A pure no_std cdylib, raw aarch64 syscalls only.

#![no_std]

use core::panic::PanicInfo;

const SYS_FCHOWNAT: usize = 54;
const SYS_FCHMODAT: usize = 53;
const SYS_SETXATTR: usize = 5;
const SYS_LSETXATTR: usize = 6;

const AT_FDCWD: isize = -100;
const AT_SYMLINK_NOFOLLOW: usize = 0x100;

const FIFO_MARKER: &[u8] = b"su_request_";

#[inline(always)]
unsafe fn sys5(
    n: usize,
    a1: usize,
    a2: usize,
    a3: usize,
    a4: usize,
    a5: usize,
) -> isize {
    let ret: isize;
    core::arch::asm!(
        "svc #0",
        inlateout("x0") a1 as isize => ret,
        in("x1") a2,
        in("x2") a3,
        in("x3") a4,
        in("x4") a5,
        in("x8") n,
        options(nostack)
    );
    ret
}

#[inline(always)]
unsafe fn sys6(
    n: usize,
    a1: usize,
    a2: usize,
    a3: usize,
    a4: usize,
    a5: usize,
    a6: usize,
) -> isize {
    let ret: isize;
    core::arch::asm!(
        "svc #0",
        inlateout("x0") a1 as isize => ret,
        in("x1") a2,
        in("x2") a3,
        in("x3") a4,
        in("x4") a5,
        in("x5") a6,
        in("x8") n,
        options(nostack)
    );
    ret
}

/// True when `path` contains the ASCII marker `su_request_`.
unsafe fn is_su_fifo(path: *const u8) -> bool {
    if path.is_null() {
        return false;
    }
    let mut start = path;
    let mut i = 0usize;
    while *start.add(i) != 0 {
        let mut j = 0usize;
        while j < FIFO_MARKER.len() {
            let c = *start.add(i + j);
            if c == 0 || c != FIFO_MARKER[j] {
                break;
            }
            j += 1;
        }
        if j == FIFO_MARKER.len() {
            return true;
        }
        i += 1;
        if i > 4096 {
            break;
        }
    }
    false
}

unsafe fn open_fifo_for_manager(path: *const u8) {
    // 0o666 so the manager uid can open the FIFO for write. The daemon itself
    // opens O_RDWR afterwards and still reads the response.
    sys5(
        SYS_FCHMODAT,
        AT_FDCWD as usize,
        path as usize,
        0o666,
        0,
        0,
    );
}

#[no_mangle]
pub unsafe extern "C" fn lchown(path: *const u8, uid: u32, gid: u32) -> i32 {
    if is_su_fifo(path) {
        open_fifo_for_manager(path);
        return 0;
    }
    sys5(
        SYS_FCHOWNAT,
        AT_FDCWD as usize,
        path as usize,
        uid as usize,
        gid as usize,
        AT_SYMLINK_NOFOLLOW,
    ) as i32
}

#[no_mangle]
pub unsafe extern "C" fn chown(path: *const u8, uid: u32, gid: u32) -> i32 {
    if is_su_fifo(path) {
        open_fifo_for_manager(path);
        return 0;
    }
    sys5(
        SYS_FCHOWNAT,
        AT_FDCWD as usize,
        path as usize,
        uid as usize,
        gid as usize,
        0,
    ) as i32
}

#[no_mangle]
pub unsafe extern "C" fn setxattr(
    path: *const u8,
    name: *const u8,
    value: *const u8,
    size: usize,
    flags: i32,
) -> i32 {
    if is_su_fifo(path) {
        return 0;
    }
    sys5(
        SYS_SETXATTR,
        path as usize,
        name as usize,
        value as usize,
        size,
        flags as usize,
    ) as i32
}

#[no_mangle]
pub unsafe extern "C" fn lsetxattr(
    path: *const u8,
    name: *const u8,
    value: *const u8,
    size: usize,
    flags: i32,
) -> i32 {
    if is_su_fifo(path) {
        return 0;
    }
    sys5(
        SYS_LSETXATTR,
        path as usize,
        name as usize,
        value as usize,
        size,
        flags as usize,
    ) as i32
}

#[panic_handler]
fn panic(_: &PanicInfo) -> ! {
    loop {}
}
