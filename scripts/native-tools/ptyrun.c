/*
 * Runs a program in a terminal of its own, for an app that can only start
 * programs with pipes. Reads frames from stdin: a type byte, a two byte length
 * and the content. 'd' is typed text, 's' is "ROWS COLS". What the program
 * prints comes out of stdout unchanged. Exits with the program's code.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <unistd.h>

static int write_all(int fd, const char *p, size_t n)
{
	while (n) {
		ssize_t k = write(fd, p, n);
		if (k < 0 && errno == EINTR) continue;
		if (k <= 0) return -1;
		p += k;
		n -= k;
	}
	return 0;
}

static void resize(int fd, int rows, int cols)
{
	struct winsize ws = { .ws_row = rows, .ws_col = cols };
	if (rows > 0 && cols > 0) ioctl(fd, TIOCSWINSZ, &ws);
}

int main(int argc, char **argv)
{
	if (argc < 4) {
		fprintf(stderr, "usage: ptyrun ROWS COLS PROGRAM [ARGS]\n");
		return 2;
	}
	int pty = open("/dev/ptmx", O_RDWR|O_NOCTTY|O_CLOEXEC), zero = 0, n;
	char name[32];
	if (pty < 0 || ioctl(pty, TIOCSPTLCK, &zero) || ioctl(pty, TIOCGPTN, &n)) {
		perror("ptyrun: no terminal");
		return 126;
	}
	snprintf(name, sizeof name, "/dev/pts/%d", n);
	resize(pty, atoi(argv[1]), atoi(argv[2]));

	pid_t pid = fork();
	if (pid < 0) { perror("ptyrun"); return 126; }
	if (!pid) {
		setsid();
		int tty = open(name, O_RDWR);
		if (tty < 0) { perror("ptyrun: terminal"); _exit(126); }
		ioctl(tty, TIOCSCTTY, 0);
		for (int i = 0; i < 3; i++) dup2(tty, i);
		if (tty > 2) close(tty);
		execvp(argv[3], argv + 3);
		perror(argv[3]);
		_exit(127);
	}
	signal(SIGPIPE, SIG_IGN);

	static char in[3 + 65535], out[65536];
	size_t have = 0;
	int open_in = 1;
	struct pollfd p[2] = { { .fd = pty, .events = POLLIN }, { .fd = 0, .events = POLLIN } };
	for (;;) {
		if (poll(p, open_in ? 2 : 1, -1) < 0) { if (errno == EINTR) continue; break; }
		if (p[0].revents) {
			ssize_t k = read(pty, out, sizeof out);
			/* The program and everything it started have let go of the terminal. */
			if (k <= 0) { if (k < 0 && errno == EINTR) continue; break; }
			if (write_all(1, out, k)) { kill(-pid, SIGHUP); break; }
		}
		if (open_in && p[1].revents) {
			ssize_t k = read(0, in + have, sizeof in - have);
			if (k < 0 && errno == EINTR) continue;
			if (k <= 0) { open_in = 0; kill(-pid, SIGHUP); kill(pid, SIGHUP); alarm(5); continue; }
			have += k;
			size_t at = 0;
			while (have - at >= 3) {
				size_t len = ((unsigned char)in[at+1] << 8) | (unsigned char)in[at+2];
				if (have - at < 3 + len) break;
				char *body = in + at + 3;
				if (in[at] == 'd') write_all(pty, body, len);
				else if (in[at] == 's' && len < 24) {
					char t[24] = { 0 };
					int r = 0, c = 0;
					for (size_t i = 0; i < len; i++) t[i] = body[i];
					if (sscanf(t, "%d %d", &r, &c) == 2) resize(pty, r, c);
				}
				at += 3 + len;
			}
			for (size_t i = at; i < have; i++) in[i - at] = in[i];
			have -= at;
		}
	}
	int st = 0;
	while (waitpid(pid, &st, 0) < 0 && errno == EINTR);
	return WIFEXITED(st) ? WEXITSTATUS(st) : 128 + WTERMSIG(st);
}
