//! Native POSIX PTY spawner for the DSHN interactive Terminal tab.
//!
//! Spawns `libbxroot.so ... /bin/bash -il` directly onto an Android kernel `/dev/ptmx` + `/dev/pts/N`
//! pseudoterminal, eliminating the secondary Node 24 `dshn-pty-runner.mjs` wrapper process
//! (~29 MB PSS, 8 threads, and per-chunk JSON/Base64 encoding overhead).

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PtySpawnResult {
    pub master_fd: i32,
    pub child_pid: i32,
}

/// Validates and clamps terminal dimensions to safe POSIX `winsize` bounds.
pub fn clamp_winsize(cols: i32, rows: i32) -> (u16, u16) {
    let c = cols.clamp(10, 400) as u16;
    let r = rows.clamp(4, 200) as u16;
    (c, r)
}

#[cfg(unix)]
mod unix_impl {
    use super::{clamp_winsize, PtySpawnResult};
    use std::ffi::CString;
    use std::io;
    use std::ptr;

    fn last_err(ctx: &str) -> String {
        format!("{ctx}: {}", io::Error::last_os_error())
    }

    /// Linux asm-generic `TIOCGPTN = _IOR('T', 0x30, unsigned int)` (`0x80045430`).
    /// Not re-exported by `libc` on Android targets, so defined explicitly.
    const TIOCGPTN_IOCTL: libc::c_ulong = 0x8004_5430;

    /// Resolves `/dev/pts/<n>` for an open `/dev/ptmx` master fd using `TIOCGPTN` (zero locale/buffer quirks).
    fn slave_pty_path(master_fd: i32) -> Result<CString, String> {
        let mut pty_num: libc::c_uint = 0;
        // SAFETY: `TIOCGPTN` writes a single `c_uint` into `pty_num` for a valid ptmx fd.
        let rc = unsafe { libc::ioctl(master_fd, TIOCGPTN_IOCTL as _, &mut pty_num) };
        if rc != 0 {
            return Err(last_err("ioctl(TIOCGPTN) failed"));
        }
        let path = format!("/dev/pts/{pty_num}");
        CString::new(path).map_err(|e| format!("Invalid slave PTY path: {e}"))
    }

    pub fn spawn_pty(
        argv: &[String],
        envp: &[String],
        cols: i32,
        rows: i32,
    ) -> Result<PtySpawnResult, String> {
        if argv.is_empty() || argv[0].is_empty() {
            return Err("argv must contain an executable path".to_string());
        }

        // Prepare ALL CStrings and null-terminated pointer tables strictly BEFORE fork()
        // so the child process performs zero heap allocations (async-signal-safe).
        let c_argv: Vec<CString> = argv
            .iter()
            .map(|s| CString::new(s.as_str()).map_err(|e| format!("Invalid argv string: {e}")))
            .collect::<Result<_, _>>()?;
        let mut argv_ptrs: Vec<*const libc::c_char> = c_argv.iter().map(|s| s.as_ptr()).collect();
        argv_ptrs.push(ptr::null());

        let c_envp: Vec<CString> = envp
            .iter()
            .map(|s| CString::new(s.as_str()).map_err(|e| format!("Invalid env string: {e}")))
            .collect::<Result<_, _>>()?;
        let mut envp_ptrs: Vec<*const libc::c_char> = c_envp.iter().map(|s| s.as_ptr()).collect();
        envp_ptrs.push(ptr::null());

        let ptmx_path = CString::new("/dev/ptmx").unwrap();
        // SAFETY: Opening `/dev/ptmx` with O_CLOEXEC ensures the master fd is never leaked to children.
        let master_fd = unsafe {
            libc::open(
                ptmx_path.as_ptr(),
                libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC,
            )
        };
        if master_fd < 0 {
            return Err(last_err("open(/dev/ptmx) failed"));
        }

        let setup_res = (|| -> Result<CString, String> {
            // SAFETY: Valid ptmx fd.
            if unsafe { libc::grantpt(master_fd) } != 0 {
                return Err(last_err("grantpt failed"));
            }
            if unsafe { libc::unlockpt(master_fd) } != 0 {
                return Err(last_err("unlockpt failed"));
            }
            let (ws_col, ws_row) = clamp_winsize(cols, rows);
            let ws = libc::winsize {
                ws_row,
                ws_col,
                ws_xpixel: 0,
                ws_ypixel: 0,
            };
            // Non-fatal if initial TIOCSWINSZ fails, though it normally succeeds.
            unsafe {
                libc::ioctl(master_fd, libc::TIOCSWINSZ as _, &ws);
            }
            slave_pty_path(master_fd)
        })();

        let slave_path = match setup_res {
            Ok(p) => p,
            Err(e) => {
                unsafe { libc::close(master_fd) };
                return Err(e);
            }
        };

        // SAFETY: Only async-signal-safe syscalls are invoked in the child branch prior to execve.
        let pid = unsafe { libc::fork() };
        if pid < 0 {
            let err = last_err("fork failed");
            unsafe { libc::close(master_fd) };
            return Err(err);
        }

        if pid == 0 {
            // --- Child process ---
            unsafe {
                libc::close(master_fd);

                // Reset signals that ART/JVM may have ignored or blocked.
                libc::signal(libc::SIGPIPE, libc::SIG_DFL);
                libc::signal(libc::SIGINT, libc::SIG_DFL);
                libc::signal(libc::SIGQUIT, libc::SIG_DFL);
                libc::signal(libc::SIGTERM, libc::SIG_DFL);
                libc::signal(libc::SIGCHLD, libc::SIG_DFL);
                libc::signal(libc::SIGTSTP, libc::SIG_DFL);
                libc::signal(libc::SIGTTIN, libc::SIG_DFL);
                libc::signal(libc::SIGTTOU, libc::SIG_DFL);

                let mut empty_set: libc::sigset_t = std::mem::zeroed();
                libc::sigemptyset(&mut empty_set);
                libc::sigprocmask(libc::SIG_SETMASK, &empty_set, ptr::null_mut());

                if libc::setsid() < 0 {
                    libc::_exit(126);
                }

                let slave_fd = libc::open(slave_path.as_ptr(), libc::O_RDWR);
                if slave_fd < 0 {
                    libc::_exit(126);
                }

                // Set slave PTY as controlling terminal of this new session.
                let _ = libc::ioctl(slave_fd, libc::TIOCSCTTY as _, 0 as libc::c_int);

                if libc::dup2(slave_fd, 0) < 0
                    || libc::dup2(slave_fd, 1) < 0
                    || libc::dup2(slave_fd, 2) < 0
                {
                    libc::_exit(126);
                }
                if slave_fd > 2 {
                    libc::close(slave_fd);
                }

                libc::execve(c_argv[0].as_ptr(), argv_ptrs.as_ptr(), envp_ptrs.as_ptr());
                libc::_exit(127);
            }
        }

        // Keep CStrings alive across fork() in parent.
        drop(c_argv);
        drop(c_envp);
        drop(slave_path);

        Ok(PtySpawnResult {
            master_fd,
            child_pid: pid,
        })
    }

    pub fn resize_pty(master_fd: i32, cols: i32, rows: i32) -> bool {
        if master_fd < 0 {
            return false;
        }
        let (ws_col, ws_row) = clamp_winsize(cols, rows);
        let ws = libc::winsize {
            ws_row,
            ws_col,
            ws_xpixel: 0,
            ws_ypixel: 0,
        };
        // SAFETY: Standard TIOCSWINSZ ioctl on master PTY fd.
        unsafe { libc::ioctl(master_fd, libc::TIOCSWINSZ as _, &ws) == 0 }
    }

    pub fn kill_pty(child_pid: i32, signal: i32) -> bool {
        if child_pid <= 0 {
            return false;
        }
        // Signal the entire PTY process group first (child called setsid()), falling back to direct pid.
        let pg_rc = unsafe { libc::kill(-child_pid, signal) };
        if pg_rc == 0 {
            return true;
        }
        unsafe { libc::kill(child_pid, signal) == 0 }
    }

    pub fn wait_pty(child_pid: i32) -> i32 {
        if child_pid <= 0 {
            return -1;
        }
        let mut status: libc::c_int = 0;
        loop {
            // SAFETY: Blocking waitpid for the spawned direct child.
            let rc = unsafe { libc::waitpid(child_pid, &mut status, 0) };
            if rc < 0 {
                let err = io::Error::last_os_error();
                if err.raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                return -1;
            }
            if libc::WIFEXITED(status) {
                return libc::WEXITSTATUS(status);
            }
            if libc::WIFSIGNALED(status) {
                return 128 + libc::WTERMSIG(status);
            }
            return 0;
        }
    }
}

#[cfg(not(unix))]
mod unix_impl {
    use super::PtySpawnResult;

    pub fn spawn_pty(
        _argv: &[String],
        _envp: &[String],
        _cols: i32,
        _rows: i32,
    ) -> Result<PtySpawnResult, String> {
        Err("Native POSIX PTY is only supported on Unix/Android targets".to_string())
    }

    pub fn resize_pty(_master_fd: i32, _cols: i32, _rows: i32) -> bool {
        false
    }

    pub fn kill_pty(_child_pid: i32, _signal: i32) -> bool {
        false
    }

    pub fn wait_pty(_child_pid: i32) -> i32 {
        -1
    }
}

pub use unix_impl::{kill_pty, resize_pty, spawn_pty, wait_pty};

#[cfg(test)]
mod tests {
    use super::clamp_winsize;

    #[test]
    fn clamp_winsize_enforces_bounds() {
        assert_eq!(clamp_winsize(80, 26), (80, 26));
        assert_eq!(clamp_winsize(0, -5), (10, 4));
        assert_eq!(clamp_winsize(999, 999), (400, 200));
    }
}
