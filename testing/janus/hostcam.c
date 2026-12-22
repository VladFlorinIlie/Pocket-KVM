// Plays the part of the remote computer opening the emulated USB webcam: asks for a mode, then
// reports the H.264 frames the app sends. Usage: hostcam <width> <height> <fps> <seconds> [out.h264]
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <sys/file.h>
#include <linux/videodev2.h>
#include "libs/errors.h"
#include "libs/frame.h"
#include "libs/logging.h"
#include "libs/memsink.h"

int main(int argc, char **argv) {
	if (argc < 5) return 2;
	US_LOGGING_INIT;
	const us_memsink_wants_s wants = {
		.width = atoi(argv[1]), .height = atoi(argv[2]), .fps = atoi(argv[3]), .format = V4L2_PIX_FMT_H264};
	FILE *out = argc > 5 ? fopen(argv[5], "wb") : NULL;
	us_memsink_s *sink = NULL;
	while (!sink) {
		sink = us_memsink_init_opened("H264-CAM", "kvmd::ucamera::h264", false, 0660, false, 0, 1);
		if (!sink) sleep(1);
	}
	us_frame_s *frame = us_frame_init();
	int frames = 0;
	const ldf end = us_get_now_monotonic() + atoi(argv[4]);
	while (us_get_now_monotonic() < end) {
		if (us_memsink_client_get(sink, frame, NULL, &wants) == 0) {
			if (flock(sink->fd, LOCK_EX) == 0) {
				sink->mem->used = 0; // Consumed, so the plugin puts the next one
				flock(sink->fd, LOCK_UN);
			}
			++frames;
			if (out) { fwrite(frame->data, 1, frame->used, out); fflush(out); }
			if (frames == 1) { printf("first frame %ux%u\n", frame->width, frame->height); fflush(stdout); }
		} else if (flock(sink->fd, LOCK_EX) == 0) {
			sink->mem->wants = wants;
			flock(sink->fd, LOCK_UN);
		}
		usleep(5000);
	}
	printf("frames %d\n", frames);
	return frames > 0 ? 0 : 1;
}
