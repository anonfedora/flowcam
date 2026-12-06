#include "adb-manager.hpp"

#include <obs-module.h>
#include <util/pipe.h>
#include <util/platform.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <set>
#include <sstream>
#include <string>
#include <thread>

namespace {

std::thread g_thread;
std::atomic<bool> g_running{false};
std::mutex g_mtx;
std::condition_variable g_cv;

std::string find_adb()
{
	// 1. adb bundled with the plugin (data/adb/...), 2. adb on PATH.
#ifdef _WIN32
	const char *bundled = "adb/adb.exe";
#else
	const char *bundled = "adb/adb";
#endif
	char *p = obs_module_file(bundled);
	std::string path;
	if (p && os_file_exists(p))
		path = std::string("\"") + p + "\"";
	bfree(p);
	return path.empty() ? std::string("adb") : path;
}

std::string run(const std::string &cmd)
{
	os_process_pipe_t *pp = os_process_pipe_create(cmd.c_str(), "r");
	if (!pp)
		return {};
	std::string out;
	uint8_t buf[1024];
	size_t n;
	while ((n = os_process_pipe_read(pp, buf, sizeof(buf))) > 0)
		out.append(reinterpret_cast<char *>(buf), n);
	os_process_pipe_destroy(pp);
	return out;
}

bool safe_serial(const std::string &s)
{
	if (s.empty() || s.size() > 128)
		return false;
	for (char c : s)
		if (!(isalnum((unsigned char)c) || c == '.' || c == ':' || c == '-' || c == '_'))
			return false;
	return true;
}

void loop(uint16_t port)
{
	const std::string adb = find_adb();
	std::set<std::string> reversed;
	bool warned = false;

	while (g_running) {
		std::string out = run(adb + " devices");
		if (out.find("List of devices") == std::string::npos) {
			if (!warned)
				blog(LOG_INFO, "[FlowCam] adb not found: USB mode disabled (Wi-Fi still works). "
					       "Install Android platform-tools or place adb in the plugin data folder.");
			warned = true;
		} else {
			std::set<std::string> present;
			std::istringstream ss(out);
			std::string line;
			while (std::getline(ss, line)) {
				auto tab = line.find('\t');
				if (tab == std::string::npos)
					continue;
				std::string serial = line.substr(0, tab);
				std::string state = line.substr(tab + 1);
				while (!state.empty() && isspace((unsigned char)state.back()))
					state.pop_back();
				if (state != "device" || !safe_serial(serial))
					continue; // "unauthorized" phones need the USB debugging prompt accepted
				present.insert(serial);
				if (!reversed.count(serial)) {
					std::string cmd = adb + " -s " + serial + " reverse tcp:" + std::to_string(port) +
							  " tcp:" + std::to_string(port);
					run(cmd);
					blog(LOG_INFO, "[FlowCam] USB phone %s ready (adb reverse :%u)", serial.c_str(), port);
					reversed.insert(serial);
				}
			}
			// forget unplugged phones so a replug re-runs reverse
			for (auto it = reversed.begin(); it != reversed.end();)
				it = present.count(*it) ? std::next(it) : reversed.erase(it);
		}
		std::unique_lock<std::mutex> lk(g_mtx);
		g_cv.wait_for(lk, std::chrono::seconds(2), [] { return !g_running.load(); });
	}
}

} // namespace

void adb_manager_start(uint16_t port)
{
	if (g_running.exchange(true))
		return;
	g_thread = std::thread(loop, port);
}

void adb_manager_stop()
{
	if (!g_running.exchange(false))
		return;
	g_cv.notify_all();
	if (g_thread.joinable())
		g_thread.join();
}
