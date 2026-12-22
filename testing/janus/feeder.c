// Plays the part of the capture chip: loops an H.264 file into uStreamer's shared memory sink,
// where PiKVM's Janus plugin picks it up. Usage: feeder <file.h264> <width> <height> <fps>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <linux/videodev2.h>
#include "libs/errors.h"
#include "libs/frame.h"
#include "libs/logging.h"
#include "libs/memsink.h"

int main(int argc, char **argv) {
	if (argc < 5) return 2;
	US_LOGGING_INIT;
	FILE *f = fopen(argv[1], "rb");
	if (!f) return 1;
	fseek(f, 0, SEEK_END);
	const long size = ftell(f);
	rewind(f);
	u8 *data = malloc(size);
	if (fread(data, 1, size, f) != (size_t)size) return 1;

	static long at[100000];
	int n = 0;
	for (long i = 0; i + 5 < size; ++i) {
		if (!memcmp(data + i, "\0\0\0\1\x09", 5)) at[n++] = i;
	}
	at[n] = size;

	us_memsink_s *sink = us_memsink_init_opened("H264", "kvmd::ustreamer::h264", true, 0660, true, 10, 1);
	if (!sink) return 1;
	us_frame_s *frame = us_frame_init();
	frame->width = atoi(argv[2]);
	frame->height = atoi(argv[3]);
	frame->format = V4L2_PIX_FMT_H264;
	frame->online = true;
	frame->gop = 30;
	int i = 0;
	while (true) {
		us_frame_set_data(frame, data + at[i], at[i + 1] - at[i]);
		frame->key = memmem(frame->data, frame->used, "\0\0\1\x65", 4) != NULL;
		frame->grab_begin_ts = frame->grab_end_ts = frame->encode_begin_ts = frame->encode_end_ts = us_get_now_monotonic();
		us_memsink_wants_s wants = {0};
		if (us_memsink_server_put(sink, frame, &wants) < 0) return 1;
		i = wants.key ? 0 : (i + 1) % n;
		usleep(1000000 / atoi(argv[4]));
	}
}
