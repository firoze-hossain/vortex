#ifndef VORTEX_FFI_H
#define VORTEX_FFI_H

#include <stdint.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

char* vortex_init(const char* data_dir, const char* download_dir);
void vortex_tick(uint64_t delta_ms);
char* vortex_preview_url(const char* url);
char* vortex_report_sniffed_streams(const char* page_url, const char* json_qualities);
char* vortex_start_stream(const char* json_req);
char* vortex_start_magnet(const char* uri, bool sequential);
char* vortex_start_torrent_bytes(const uint8_t* data, uintptr_t len, bool sequential);
char* vortex_get_tasks_json(const char* filter);
bool vortex_pause_task(uint64_t id);
bool vortex_resume_task(uint64_t id);
bool vortex_remove_task(uint64_t id, bool delete_files);
bool vortex_toggle_sequential(uint64_t id);
char* vortex_get_config_json(void);
char* vortex_update_config(const char* json_cfg);
char* vortex_check_update(const char* current_version);
void vortex_free_string(char* ptr);

#ifdef __cplusplus
}
#endif

#endif /* VORTEX_FFI_H */
