// LiBurn (card 989fc8a1, B8): tsMuxeR without freetype – LiBurn never renders text subtitles (SRT) into the stream, so the
// renderer is an empty stand-in. Same class name as the original, which stays untouched in the sources.
#ifndef TEXT_SUBTITLES_RENDER_FT_H_
#define TEXT_SUBTITLES_RENDER_FT_H_
#include "../textSubtitlesRender.h"
namespace text_subtitles
{
class TextSubtitlesRenderFT final : public TextSubtitlesRender
{
   public:
    TextSubtitlesRenderFT() = default;
    ~TextSubtitlesRenderFT() override = default;
    void setRenderSize(int width, int height) override { m_width = width; m_height = height; }
    void drawText(const std::string&, RECT*) override {}
    void setFont(const Font& font) override { m_font = font; }
    void getTextSize(const std::string&, SIZE* s) override { s->cx = 0; s->cy = 0; }
    int getLineSpacing() override { return 0; }
    int getBaseline() override { return 0; }
    void flushRasterBuffer() override {}
};
}  // namespace text_subtitles
#endif
