#include "pairing-dialog.hpp"
#include "flowcam.h"

#include <obs-frontend-api.h>
#include <obs-module.h>

#include <QDialog>
#include <QImage>
#include <QLabel>
#include <QPixmap>
#include <QVBoxLayout>

#include <vector>

void pairing_dialog_show(FlowcamHub *hub)
{
	if (!hub)
		return;
	char uri[512] = {0}, token[16] = {0}, ip[64] = {0};
	flowcam_hub_pairing_uri(hub, uri, sizeof(uri));
	flowcam_hub_pairing_token(hub, token, sizeof(token));
	flowcam_hub_local_ip(ip, sizeof(ip));

	uint32_t w = 0;
	flowcam_qr_encode(uri, nullptr, 0, &w);
	std::vector<uint8_t> modules((size_t)w * w);
	if (!w || !flowcam_qr_encode(uri, modules.data(), modules.size(), &w))
		return;

	const int scale = 8, quiet = 4;
	const int size = (int)(w + 2 * quiet) * scale;
	QImage img(size, size, QImage::Format_RGB32);
	img.fill(Qt::white);
	for (uint32_t y = 0; y < w; y++)
		for (uint32_t x = 0; x < w; x++)
			if (modules[y * w + x])
				for (int dy = 0; dy < scale; dy++)
					for (int dx = 0; dx < scale; dx++)
						img.setPixel((int)(x + quiet) * scale + dx, (int)(y + quiet) * scale + dy,
							     qRgb(0, 0, 0));

	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto *dlg = new QDialog(main);
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setWindowTitle(obs_module_text("FlowCam.Pairing.Title"));
	auto *layout = new QVBoxLayout(dlg);
	auto *qr = new QLabel(dlg);
	qr->setPixmap(QPixmap::fromImage(img));
	qr->setAlignment(Qt::AlignCenter);
	auto *text = new QLabel(dlg);
	text->setTextFormat(Qt::RichText);
	text->setAlignment(Qt::AlignCenter);
	text->setText(QString("<p>%1</p><p style='font-size:20px'><b>PIN %2</b></p><p>%3:%4</p>")
			      .arg(obs_module_text("FlowCam.Pairing.Instructions"))
			      .arg(token)
			      .arg(ip)
			      .arg(flowcam_hub_port(hub)));
	layout->addWidget(qr);
	layout->addWidget(text);
	dlg->show();
}
