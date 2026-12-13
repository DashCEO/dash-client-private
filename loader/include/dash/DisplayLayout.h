#pragma once
#include <algorithm>
#include <cmath>

namespace dash {
struct DisplayLayout { int width, height; float dpi; };

// Fit this application's content to the current monitor, without changing the
// user's Windows DPI or resolution. A small desktop may require smaller UI text.
inline DisplayLayout fitDisplay(int designWidth, int designHeight, int workWidth, int workHeight, unsigned dpi) {
    workWidth = std::max(1, workWidth);
    workHeight = std::max(1, workHeight);
    const double scale = std::min({std::max(1u, dpi) / 96.0,
        static_cast<double>(workWidth) / std::max(1, designWidth),
        static_cast<double>(workHeight) / std::max(1, designHeight)});
    return {std::clamp(static_cast<int>(std::floor(designWidth * scale)), 1, workWidth),
        std::clamp(static_cast<int>(std::floor(designHeight * scale)), 1, workHeight), static_cast<float>(scale * 96.0)};
}
inline DisplayLayout fitDialogDisplay(int clientWidth, int clientHeight, int workWidth, int workHeight,
                                      unsigned dpi, int chromeWidth, int chromeHeight) {
    chromeWidth = std::max(0, chromeWidth);
    chromeHeight = std::max(0, chromeHeight);
    auto fit = fitDisplay(clientWidth, clientHeight, workWidth - chromeWidth, workHeight - chromeHeight, dpi);
    fit.width += chromeWidth;
    fit.height += chromeHeight;
    return fit;
}
}
