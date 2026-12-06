// FlowCam OBS plugin entry point.
#include "adb-manager.hpp"
#include "flowcam-source.hpp"
#include "flowcam.h"
#include "pairing-dialog.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <util/platform.h>

#include <cstdlib>
#include <string>

OBS_DECLARE_MODULE()
OBS_MODULE_USE_DEFAULT_LOCALE("flowcam", "en-US")

static FlowcamHub *g_hub = nullptr;

FlowcamHub *flowcam_global_hub()
{
	return g_hub;
}

MODULE_EXPORT const char *obs_module_description(void)
{
	return "FlowCam: use your Android phone as a low-latency OBS camera (USB + Wi-Fi).";
}

static void rust_log(int32_t level, const char *msg)
{
	blog(level == 0 ? LOG_ERROR : level == 1 ? LOG_WARNING : LOG_INFO, "[FlowCam] %s", msg);
}

static std::string host_name()
{
	const char *h = std::getenv("COMPUTERNAME");
	if (!h)
		h = std::getenv("HOSTNAME");
	return std::string("OBS on ") + (h ? h : "this PC");
}

bool obs_module_load(void)
{
	flowcam_set_log_callback(rust_log);

	char *dir = obs_module_config_path("");
	os_mkdirs(dir);
	const std::string name = host_name();
	FlowcamHubConfig cfg = {};
	cfg.port = 47470;
	cfg.data_dir = dir;
	cfg.instance_name = name.c_str();
	g_hub = flowcam_hub_start(&cfg);
	bfree(dir);
	if (!g_hub) {
		blog(LOG_ERROR, "[FlowCam] could not start (is port 47470 in use?)");
		return false;
	}

	register_flowcam_source();
	adb_manager_start(flowcam_hub_port(g_hub));
	obs_frontend_add_tools_menu_item(obs_module_text("FlowCam.Pairing.Title"),
					 [](void *) { pairing_dialog_show(g_hub); }, nullptr);
	blog(LOG_INFO, "[FlowCam] loaded");
	return true;
}

void obs_module_unload(void)
{
	adb_manager_stop();
	flowcam_hub_stop(g_hub);
	g_hub = nullptr;
}
