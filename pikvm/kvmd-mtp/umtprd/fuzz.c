// Sends uMTP-Responder what no honest computer would, without USB in between. See fuzz.sh.
#define _GNU_SOURCE
#include "buildconf.h"

#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>

#include "mtp.h"
#include "mtp_constant.h"
#include "fs_handles_db.h"
#include "mtp_cfg.h"
#include "usb_gadget.h"
#include "usb_gadget_fct.h"

#define COUNT(x) (sizeof(x) / sizeof((x)[0]))

void __lsan_do_leak_check(void);

mtp_ctx * mtp_context;
volatile sig_atomic_t shutdown_requested = 0;
void * io_thread(void * arg) { return NULL; }

static const uint16_t OPS[] = {
	0x1001, 0x1002, 0x1003, 0x1004, 0x1005, 0x1006, 0x1007, 0x1008, 0x1009, 0x100A, 0x100B, 0x100C, 0x100D, 0x1014, 0x1015, 0x1016, 0x101B,
	0x95C1, 0x95C2, 0x95C3, 0x95C4, 0x95C5, 0x9801, 0x9802, 0x9803, 0x9804, 0x9805, 0x9806, 0x9810, 0x9811,
};
enum { SEND_OBJECT_INFO = 0x100C, SEND_PARTIAL_OBJECT = 0x95C2, TRUNCATE = 0x95C3, SET_PROP = 0x9804 };

static uint64_t seed;
static uint32_t storage;

static uint32_t rnd(void)
{
	seed ^= seed << 13; seed ^= seed >> 7; seed ^= seed << 17;
	return (uint32_t)(seed >> 16);
}

// Mostly numbers that mean something: handles, properties, sizes at a border
static uint32_t val(void)
{
	static const uint32_t v[] = {
		0, 1, 2, 3, 4, 5, 7, 0xffffffff, 0xfffffffe, 0x80000000, 0x7fffffff, 512, 8192, 0x3001, 0x3000, 0x5001, 0xD402,
		0xDC01, 0xDC02, 0xDC03, 0xDC04, 0xDC07, 0xDC08, 0xDC09, 0xDC0B, 0xDC41, 0xDC44,
	};
	switch (rnd() % 5) {
		case 0: return rnd();
		case 1: return rnd() % 64;
		case 2: return storage;
		default: return v[rnd() % COUNT(v)];
	}
}

static void p32(unsigned char * b, uint32_t v) { memcpy(b, &v, 4); }
static void p16(unsigned char * b, uint16_t v) { memcpy(b, &v, 2); }

static int header(unsigned char * b, uint32_t len, uint16_t type, uint16_t op, uint32_t tx)
{
	p32(b, len); p16(b + 4, type); p16(b + 6, op); p32(b + 8, tx);
	return 12;
}

static void make_files(const char * dir)
{
	static const char * names[] = {"d", "d/e", "big", "s.txt", "d/f", "zero", "\xc8\x99.bin"};
	static char data[2500000];
	char path[4096];
	for (int i = 0; i < COUNT(names); i++) {
		snprintf(path, sizeof(path), "%s/%s", dir, names[i]);
		if (i < 2) {
			mkdir(path, 0755);
		} else {
			int f = open(path, O_CREAT | O_WRONLY, 0644);
			if (f >= 0) {
				if (write(f, data, i == 2 ? (rnd() % 8 ? 70000 : sizeof(data)) : i == 5 ? 0 : rnd() % 9000) < 0) {}
				close(f);
			}
		}
	}
}

static void close_session(void)
{
	pthread_mutex_lock(&mtp_context->inotify_mutex);
	if (mtp_context->fs_db)
		deinit_fs_db(mtp_context->fs_db);
	mtp_context->fs_db = 0;
	pthread_mutex_unlock(&mtp_context->inotify_mutex);
}

// The part after a command: an object, a new name, or nothing sensible
static int fill_data(unsigned char * b, uint16_t * op)
{
	static const int sizes[] = {0, 1, 2, 3, 4, 8, 11, 52, 53, 200, 500, 4000};
	for (int i = 12; i < 4200; i++)
		b[i] = rnd();
	if (*op == SEND_OBJECT_INFO || rnd() % 4 == 0) {
		static const char * names[] = {"a", "b.txt", "..", "../x", "dir", "", "\xc8\x99"};
		const char * s = names[rnd() % COUNT(names)];
		int len = strlen(s) + 1, at = 12 + 0x34;
		*op = SEND_OBJECT_INFO;
		memset(b + 12, 0, 64);
		p32(b + 12, storage); p16(b + 16, rnd() % 3 ? 0x3000 : 0x3001); p32(b + 20, val());
		b[at] = rnd() % 10 ? len : rnd();
		for (int i = 0; i < len; i++) { b[at + 1 + 2 * i] = s[i]; b[at + 2 + 2 * i] = 0; }
		return 0x35 + 2 * len + 3;
	}
	if (*op == SET_PROP) {
		int len = rnd() % 256;
		b[12] = rnd() % 10 ? len : rnd();
		for (int i = 0; i < len; i++) { b[13 + 2 * i] = "ab./\\ \x01z"[rnd() % 8]; b[14 + 2 * i] = rnd() % 9 ? 0 : rnd(); }
		return 1 + 2 * len;
	}
	return sizes[rnd() % COUNT(sizes)];
}

int main(int argc, char ** argv)
{
	if (argc != 5) {
		fprintf(stderr, "Usage: fuzz <seed> <messages> <config> <folder>\n");
		return 2;
	}
	seed = strtoull(argv[1], NULL, 10) * 0x9E3779B97F4A7C15ull | 1;
	long left = atol(argv[2]);
	unsigned char b[20000];

	// Or it would make files of many gigabytes, and send them
	struct rlimit limit = {6000000, 6000000};
	setrlimit(RLIMIT_FSIZE, &limit);
	signal(SIGXFSZ, SIG_IGN);

	int usb[2], room = 1 << 21;
	socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_NONBLOCK, 0, usb);
	setsockopt(usb[1], SOL_SOCKET, SO_SNDBUF, &room, sizeof(room));

	mtp_context = mtp_init_responder();
	mtp_load_config_file(mtp_context, argv[3]);
	usb_gadget * gadget = calloc(1, sizeof(usb_gadget));
	gadget->usb_device = -1;
	for (int i = 0; i < EP_NB_OF_DESCRIPTORS; i++)
		gadget->ep_handles[i] = open("/dev/null", O_WRONLY);
	gadget->ep_handles[EP_DESCRIPTOR_OUT] = usb[0];
	mtp_context->wrbuffer = calloc(1, mtp_context->usb_wr_buffer_max_size);
	mtp_context->rdbuffer = calloc(1, mtp_context->usb_rd_buffer_max_size);
	mtp_context->rdbuffer2 = calloc(1, mtp_context->usb_rd_buffer_max_size);
	mtp_set_usb_handle(mtp_context, gadget, 512);
	storage = mtp_get_storage_id_by_name(mtp_context, "S");

	uint32_t tx = 0;
	for (long round = 0; left > 0; round++) {
		int kind = rnd() % 10, params = rnd() % 6, len = 12 + 4 * params;
		uint16_t op = OPS[rnd() % COUNT(OPS)];
		tx++;
		if (round % 400 == 0)
			make_files(argv[4]);
		if (!mtp_context->fs_db || rnd() % 300 == 0) {
			header(b, 16, 1, 0x1002, tx); p32(b + 12, 1);
			send(usb[1], b, 16, 0);
			header(b, 24, 1, 0x1007, tx); p32(b + 12, storage); p32(b + 16, 0); p32(b + 20, 0xffffffff);
			send(usb[1], b, 24, 0);
		}
		header(b, rnd() % 20 ? len : val(), 1, op, tx);
		for (int i = 0; i < params; i++)
			p32(b + 12 + 4 * i, val());
		if ((op == TRUNCATE || op == SEND_PARTIAL_OBJECT) && params > 2)
			p32(b + 20, 0);
		if (kind == 9) {
			len = 1 + rnd() % 9000;
			for (int i = 0; i < len; i++)
				b[i] = rnd();
		}
		send(usb[1], b, rnd() % 30 ? len : 1 + rnd() % len, 0);
		if (kind >= 4 && kind < 9) {
			int size = fill_data(b, &op);
			header(b, rnd() % 10 ? 12 + size : val(), 2, op, tx);
			send(usb[1], b, rnd() % 20 ? 12 + size : 1 + rnd() % (12 + size), 0);
		}
		while (recv(usb[0], b, 1, MSG_PEEK) > 0) {
			mtp_incoming_packet(mtp_context);
			left--;
		}
		if (rnd() % 2000 == 0)
			close_session();
	}

	close_session();
	int files = 0;
	for (int i = 0; i < 1000; i++)
		files += fcntl(i, F_GETFD) != -1;
	free(mtp_context->wrbuffer); free(mtp_context->rdbuffer); free(mtp_context->rdbuffer2);
	mtp_context->wrbuffer = mtp_context->rdbuffer = mtp_context->rdbuffer2 = NULL;
	fflush(NULL);
	__lsan_do_leak_check();
	if (files > 20) {
		fprintf(stderr, "ERROR: %d files are still open\n", files);
		_exit(1);
	}
	_exit(0);
}
