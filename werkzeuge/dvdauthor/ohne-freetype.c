/* LiBurn (card 98cd85a0): spumux without freetype – only PNG pictures, no text subtitles. subfont.c defines these only
 * with HAVE_FREETYPE; spumux refers to them all the same. Same defaults as subfont.c. */
#include "config.h"
#include <stddef.h>
#include "compat.h"
#include "subglobals.h"
#include "subfont.h"

float text_font_scale_factor = 28.0;
float subtitle_font_thickness = 3.0;
colorspec subtitle_fill_color = {255, 255, 255, 255}, subtitle_outline_color = {0, 0, 0, 255}, subtitle_shadow_color = {0, 0, 0, 255};
int subtitle_shadow_dx = 0, subtitle_shadow_dy = 0;
char *sub_font = NULL;
font_desc_t *vo_font = NULL;
