/*
 * Starts a statically linked program that Android won't run itself, because it
 * lies in the app's data and not in its library folder. Maps the program where
 * it wants to be, and jumps into it. Used for OpenAI's Codex, unmodified.
 *
 * ROOT (…/files/codex/package) holds the real programs in real/, and links to
 * this file in bin/ and codex-path/. The link's name says which one to run;
 * under any other name it is codex, which starts itself again in several ways.
 *
 * Some calls of the program get another answer, through a seccomp filter that
 * only looks at calls made from the program's own code:
 *   - /etc/resolv.conf, which Android doesn't have, is ROOT/../resolv.conf
 *   - /proc/self/exe is ROOT/bin/<name>, so it finds its own folder
 *   - SIGSYS stays unblocked, since a blocked one ends the program
 * Calls Android's filter forbids fail with ENOSYS and don't end the program.
 *
 * No libc: the signal handler runs inside the program, with the program's TLS.
 */
#include <elf.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <asm/unistd.h>
#include <stddef.h>
#include <stdint.h>

#ifndef APP
#define APP "cc.agentlabs.opencode"
#endif

#define AT_FDCWD (-100)
#define PROT_RX 5
#define PROT_RW 3
#define MAP_PRIVATE 2
#define MAP_FIXED 0x10
#define MAP_ANON 0x20
#define EACCES_ 13
#define EINVAL_ 22
#define ENOSYS_ 38
#define SIGSYS_BIT (1UL << 30)

#ifdef __aarch64__
#define ARCH AUDIT_ARCH_AARCH64
static long sys(long n, long a, long b, long c, long d, long e, long f) {
  register long x8 __asm__("x8") = n, x0 __asm__("x0") = a, x1 __asm__("x1") = b, x2 __asm__("x2") = c,
    x3 __asm__("x3") = d, x4 __asm__("x4") = e, x5 __asm__("x5") = f;
  __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory", "cc");
  return x0;
}
__asm__(".globl _start\n_start:\n mov x29, #0\n mov x30, #0\n mov x0, sp\n and sp, x0, #-16\n b start_c\n");
static _Noreturn void enter(long *sp, uintptr_t entry) {
  __asm__ volatile("mov sp, %0\n mov x0, #0\n mov x29, #0\n mov x30, #0\n br %1" : : "r"(sp), "r"(entry) : "x0");
  __builtin_unreachable();
}
/* fault address, 31 registers, sp, pc … after flags, link, stack and mask. */
struct context { unsigned long flags, link; void *stack; int sflags; unsigned long size; unsigned long mask; char unused[120]; unsigned long fault __attribute__((aligned(16))); unsigned long regs[31]; };
#define ARG(c, i) ((c)->regs[i])
#define RESULT(c) ((c)->regs[0])
#else
#define ARCH AUDIT_ARCH_X86_64
static long sys(long n, long a, long b, long c, long d, long e, long f) {
  long r; register long r10 __asm__("r10") = d, r8 __asm__("r8") = e, r9 __asm__("r9") = f;
  __asm__ volatile("syscall" : "=a"(r) : "a"(n), "D"(a), "S"(b), "d"(c), "r"(r10), "r"(r8), "r"(r9) : "rcx", "r11", "memory");
  return r;
}
__asm__(".globl _start\n_start:\n xor %ebp,%ebp\n mov %rsp,%rdi\n and $-16,%rsp\n call start_c\n");
__asm__("restore:\n mov $15,%eax\n syscall\n");
extern void restore(void) __attribute__((visibility("hidden")));
static _Noreturn void enter(long *sp, uintptr_t entry) {
  __asm__ volatile("mov %0,%%rsp\n xor %%edx,%%edx\n xor %%ebp,%%ebp\n jmp *%1" : : "r"(sp), "r"(entry) : "rdx");
  __builtin_unreachable();
}
/* r8-r15, di, si, bp, bx, dx, ax, … */
struct context { unsigned long flags, link; void *stack; int sflags; unsigned long size; unsigned long regs[23]; void *fp; unsigned long unused[8]; unsigned long mask; };
static const unsigned char order[] = {8, 9, 12, 2, 0, 1};
#define ARG(c, i) ((c)->regs[order[i]])
#define RESULT(c) ((c)->regs[13])
#endif

struct info { int signo, err, code; void *address; int nr; unsigned arch; };
struct action { void (*handler)(int, struct info *, void *); unsigned long flags; void (*restorer)(void); unsigned long mask; };

static char root[256], self[300], dns[300];
static uintptr_t page = 4096;

/* The compiler may call these. */
void *memcpy(void *to, const void *from, size_t n) { char *t = to; const char *f = from; while (n--) *t++ = *f++; return to; }
void *memset(void *to, int c, size_t n) { char *t = to; while (n--) *t++ = c; return to; }
static size_t len(const char *s) { size_t n = 0; while (s[n]) n++; return n; }
static int same(const char *a, const char *b) { while (*a && *a == *b) a++, b++; return *a == *b; }
static int starts(const char *s, const char *with) { while (*with) if (*s++ != *with++) return 0; return 1; }
static int holds(const char *s, const char *what) { for (; *s; s++) if (starts(s, what)) return 1; return 0; }
static char *put(char *to, const char *s) { while ((*to = *s++)) to++; return to; }
static const char *base(const char *path) { const char *b = path; for (; *path; path++) if (*path == '/') b = path + 1; return b; }

static _Noreturn void die(const char *what) {
  sys(__NR_write, 2, (long)"staticld: ", 10, 0, 0, 0);
  sys(__NR_write, 2, (long)what, len(what), 0, 0, 0);
  sys(__NR_write, 2, (long)"\n", 1, 0, 0, 0);
  sys(__NR_exit_group, 126, 0, 0, 0, 0, 0);
  __builtin_unreachable();
}

static long at_open(long dir, const char *path, long flags, long mode) {
  return sys(__NR_openat, dir, (long)(path && same(path, "/etc/resolv.conf") ? dns : path), flags, mode, 0, 0);
}

static long at_readlink(long dir, const char *path, char *to, size_t size) {
  if (path && same(path, "/proc/self/exe")) {
    size_t n = len(self);
    if (n > size) n = size;
    memcpy(to, self, n);
    return n;
  }
  /* The links in ROOT lead here. For the program they are its files. ROOT itself may have been spelled another way. */
  if (path && (holds(path, "/codex/package/bin/") || holds(path, "/codex/package/codex-path/"))) {
    long r = sys(__NR_readlinkat, dir, (long)path, (long)to, size, 0, 0);
    return r > 0 ? -EINVAL_ : r;
  }
  return sys(__NR_readlinkat, dir, (long)path, (long)to, size, 0, 0);
}

#ifdef __x86_64__
/* Only for an emulator: apps there may not use these, and arm64 never had them. */
static long old_call(int nr, long a, long b, long c, long d, long e) {
  long time[2];
  switch (nr) {
    case __NR_stat: return sys(__NR_newfstatat, AT_FDCWD, a, b, 0, 0, 0);
    case __NR_lstat: return sys(__NR_newfstatat, AT_FDCWD, a, b, 0x100, 0, 0);
    case __NR_access: return sys(__NR_faccessat, AT_FDCWD, a, b, 0, 0, 0);
    case __NR_pipe: return sys(__NR_pipe2, a, 0, 0, 0, 0, 0);
    case __NR_dup2: return a == b ? (sys(__NR_fcntl, a, 1, 0, 0, 0, 0) < 0 ? -9 : b) : sys(__NR_dup3, a, b, 0, 0, 0, 0);
    case __NR_fork: return sys(__NR_clone, 17, 0, 0, 0, 0, 0);
    case __NR_rename: return sys(__NR_renameat, AT_FDCWD, a, AT_FDCWD, b, 0, 0);
    case __NR_link: return sys(__NR_linkat, AT_FDCWD, a, AT_FDCWD, b, 0, 0);
    case __NR_symlink: return sys(__NR_symlinkat, a, AT_FDCWD, b, 0, 0, 0);
    case __NR_mkdir: return sys(__NR_mkdirat, AT_FDCWD, a, b, 0, 0, 0);
    case __NR_rmdir: return sys(__NR_unlinkat, AT_FDCWD, a, 0x200, 0, 0, 0);
    case __NR_unlink: return sys(__NR_unlinkat, AT_FDCWD, a, 0, 0, 0, 0);
    case __NR_chmod: return sys(__NR_fchmodat, AT_FDCWD, a, b, 0, 0, 0);
    case __NR_getdents: return -ENOSYS_;
    case __NR_epoll_create: return sys(__NR_epoll_create1, 0, 0, 0, 0, 0, 0);
    case __NR_epoll_wait: return sys(__NR_epoll_pwait, a, b, c, d, 0, 8);
    case __NR_eventfd: return sys(__NR_eventfd2, a, 0, 0, 0, 0, 0);
    case __NR_inotify_init: return sys(__NR_inotify_init1, 0, 0, 0, 0, 0, 0);
    case __NR_poll:
      time[0] = c / 1000; time[1] = c % 1000 * 1000000;
      return sys(__NR_ppoll, a, b, (int)c < 0 ? 0 : (long)time, 0, 8, 0);
    case __NR_select:
      if (e) { time[0] = ((long *)e)[0]; time[1] = ((long *)e)[1] * 1000; }
      return sys(__NR_pselect6, a, b, c, d, e ? (long)time : 0, 0);
  }
  return -ENOSYS_;
}
#endif

/* The mask to go back to is in the context. */
static long at_mask(struct context *c, long how, const unsigned long *set, unsigned long *old) {
  unsigned long now = c->mask, change = set ? *set : 0;
  if (set) {
    if (how == 0) c->mask |= change; else if (how == 1) c->mask &= ~change; else if (how == 2) c->mask = change; else return -EINVAL_;
    c->mask &= ~SIGSYS_BIT;
  }
  if (old) *old = now;
  return 0;
}

static void on_call(int signal, struct info *i, void *context) {
  struct context *c = context;
  long r = -ENOSYS_;
  if (i->code != 1) return;
  switch (i->nr) {
    case __NR_openat: r = at_open(ARG(c, 0), (char *)ARG(c, 1), ARG(c, 2), ARG(c, 3)); break;
    case __NR_rt_sigprocmask: r = at_mask(c, ARG(c, 0), (unsigned long *)ARG(c, 1), (unsigned long *)ARG(c, 2)); break;
    case __NR_readlinkat: r = at_readlink(ARG(c, 0), (char *)ARG(c, 1), (char *)ARG(c, 2), ARG(c, 3)); break;
#ifdef __x86_64__
    case __NR_open: r = at_open(AT_FDCWD, (char *)ARG(c, 0), ARG(c, 1), ARG(c, 2)); break;
    case __NR_readlink: r = at_readlink(AT_FDCWD, (char *)ARG(c, 0), (char *)ARG(c, 1), ARG(c, 2)); break;
    default: r = old_call(i->nr, ARG(c, 0), ARG(c, 1), ARG(c, 2), ARG(c, 3), ARG(c, 4)); break;
#endif
  }
  RESULT(c) = r;
}

static void watch(uintptr_t end) {
  struct action a;
  /* Filled in here: as a constant it would need relocating. */
  a.handler = on_call; a.flags = 4 /* SA_SIGINFO */ | 0x40000000 /* SA_NODEFER */ | 0x10000000 /* SA_RESTART */; a.restorer = 0; a.mask = 0;
#ifdef __x86_64__
  a.flags |= 0x04000000; a.restorer = restore;
#endif
  if (sys(__NR_rt_sigaction, 31, (long)&a, 0, 8, 0, 0)) die("no signal handler");
  /* The caller may have blocked it, and a blocked one ends the program. */
  unsigned long only = SIGSYS_BIT;
  sys(__NR_rt_sigprocmask, 1, (long)&only, 0, 8, 0, 0);
#define LOAD(what) BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, what))
  struct sock_filter f[24]; int n = 0, k = 0; unsigned calls[5];
  calls[k++] = __NR_openat; calls[k++] = __NR_readlinkat; calls[k++] = __NR_rt_sigprocmask;
#ifdef __x86_64__
  calls[k++] = __NR_open; calls[k++] = __NR_readlink;
#endif
  /* Little endian: the upper half of the address comes second. */
  f[n++] = (struct sock_filter)LOAD(arch);
  f[n++] = (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, ARCH, 0, k + 7);
  f[n++] = (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, instruction_pointer) + 4);
  f[n++] = (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, 0, 0, k + 5);
  f[n++] = (struct sock_filter)BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, instruction_pointer));
  f[n++] = (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, (unsigned)end, k + 3, 0);
  f[n++] = (struct sock_filter)LOAD(nr);
  for (int i = 0; i < k; i++) f[n++] = (struct sock_filter)BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, calls[i], k - i, 0);
  f[n++] = (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
  f[n++] = (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP);
  f[n++] = (struct sock_filter)BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
  struct sock_fprog p = {n, f};
  /* Without it (an emulator) the program still runs, and finds less. */
  if (!sys(__NR_prctl, 38 /* PR_SET_NO_NEW_PRIVS */, 1, 0, 0, 0, 0)) sys(__NR_prctl, 22 /* PR_SET_SECCOMP */, 2, (long)&p, 0, 0, 0);
}

static void find_root(const char *started_as) {
  size_t n = len(started_as);
  const char *dirs[] = {"/bin/", "/codex-path/"};
  if (n < sizeof root && started_as[0] == '/')
    for (int i = 0; i < 2; i++) {
      size_t d = len(dirs[i]), b = n - len(base(started_as));
      if (b <= d || !starts(started_as + b - d, dirs[i])) continue;
      memcpy(root, started_as, b - d); root[b - d] = 0;
      char *e = put(self, root); put(e, "/codex-package.json");
      if (!sys(__NR_faccessat, AT_FDCWD, (long)self, 0, 0, 0, 0)) return;
    }
#ifdef TEST_ROOT
  put(root, TEST_ROOT);
#else
  /* Started again as /proc/self/exe, with no environment. Work profiles have another number. */
  unsigned user = sys(__NR_getuid, 0, 0, 0, 0, 0, 0) / 100000;
  char digits[12]; int i = 11; digits[i] = 0;
  do digits[--i] = '0' + user % 10; while (user /= 10);
  put(put(put(root, "/data/user/"), digits + i), "/" APP "/files/codex/package");
#endif
}

static uintptr_t load(const char *path, long *aux_phdr, long *aux_phnum, uintptr_t *end) {
  long fd = sys(__NR_openat, AT_FDCWD, (long)path, 0x80000, 0, 0, 0);
  if (fd < 0) die(path);
  Elf64_Ehdr h; Elf64_Phdr ph[16];
  if (sys(__NR_read, fd, (long)&h, sizeof h, 0, 0, 0) != sizeof h || h.e_ident[0] != 0x7f || (h.e_type != ET_EXEC && h.e_type != ET_DYN) || h.e_phnum > 16 || h.e_phentsize != sizeof *ph) die("not a static program");
  if (sys(__NR_pread64, fd, (long)ph, h.e_phnum * sizeof *ph, h.e_phoff, 0, 0) != (long)(h.e_phnum * sizeof *ph)) die("can't read the program");
  /* One that may lie anywhere goes low too: the filter tells its calls by their address. */
  uintptr_t at = h.e_type == ET_DYN ? 0x10000000 : 0;
  *end = 0;
  for (int i = 0; i < h.e_phnum; i++) {
    if (ph[i].p_type == PT_INTERP) die("not a static program");
    if (ph[i].p_type != PT_LOAD) continue;
    ph[i].p_vaddr += at;
    uintptr_t from = ph[i].p_vaddr & -page, shift = ph[i].p_vaddr - from;
    uintptr_t file_end = ph[i].p_vaddr + ph[i].p_filesz, mem_end = ph[i].p_vaddr + ph[i].p_memsz, file_page = (file_end + page - 1) & -page;
    int prot = (ph[i].p_flags & PF_R ? 1 : 0) | (ph[i].p_flags & PF_W ? 2 : 0) | (ph[i].p_flags & PF_X ? 4 : 0);
    if (sys(__NR_mmap, from, ph[i].p_filesz + shift, prot, MAP_PRIVATE | MAP_FIXED, fd, ph[i].p_offset - shift) != (long)from) die("can't map the program");
    if (mem_end > file_end) {
      if (file_page > file_end && prot & 2) memset((void *)file_end, 0, (mem_end < file_page ? mem_end : file_page) - file_end);
      if (mem_end > file_page && sys(__NR_mmap, file_page, mem_end - file_page, prot, MAP_PRIVATE | MAP_FIXED | MAP_ANON, -1, 0) != (long)file_page) die("no memory");
    }
    if (ph[i].p_offset <= h.e_phoff && h.e_phoff < ph[i].p_offset + ph[i].p_filesz) *aux_phdr = ph[i].p_vaddr + h.e_phoff - ph[i].p_offset;
    if (mem_end > *end) *end = mem_end;
  }
  sys(__NR_close, fd, 0, 0, 0, 0, 0);
  *aux_phnum = h.e_phnum;
  return at + h.e_entry;
}

__attribute__((used, visibility("hidden"))) _Noreturn void start_c(long *sp) {
  long argc = sp[0]; char **argv = (char **)(sp + 1);
  long *p = sp + 1 + argc + 1;
  while (*p) p++;
  Elf64_auxv_t *aux = (Elf64_auxv_t *)(p + 1), *a;
  const char *started_as = argc ? argv[0] : "";
  for (a = aux; a->a_type; a++) if (a->a_type == AT_EXECFN) started_as = (char *)a->a_un.a_val; else if (a->a_type == AT_PAGESZ) page = a->a_un.a_val;
#ifdef TEST_ROOT
  if (argc) started_as = argv[0]; /* qemu gives the real path */
#endif
  find_root(started_as);
  const char *name = base(started_as);
  if (!same(name, "codex-code-mode-host") && !same(name, "rg")) name = "codex";
  char program[300];
  put(put(put(program, root), "/real/"), name);
  put(put(put(self, root), same(name, "rg") ? "/codex-path/" : "/bin/"), name);
  put(put(dns, root), "/../resolv.conf");
  long phdr = 0, phnum = 0; uintptr_t end, entry = load(program, &phdr, &phnum, &end);
  for (a = aux; a->a_type; a++) switch (a->a_type) {
    case AT_PHDR: a->a_un.a_val = phdr; break;
    case AT_PHNUM: a->a_un.a_val = phnum; break;
    case AT_ENTRY: a->a_un.a_val = entry; break;
    case AT_BASE: a->a_un.a_val = 0; break;
  }
  watch(end);
  enter(sp, entry);
}
