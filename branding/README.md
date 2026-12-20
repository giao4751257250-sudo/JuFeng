# 聚峰图标

![Android 自适应图标渲染](Android-color.png) ![系统单色主题示例](Android-themed.png)

- [彩色母图](JuFeng.png) 的画布为 1254 × 1254 像素。白、青、蓝三层山脊对应多张图聚在一起，金色日轮用于小尺寸识别。
- [单色矢量稿](JuFeng-Mono.svg) 单独描绘山脊和负空间，Android 13 及以上可使用系统主题色。上方两图由 Android 15 模拟器的 AdaptiveIconDrawable 渲染。桌面图标最终形状与颜色取决于启动器设置。
- [应用图标入口](../app/src/main/res/mipmap-anydpi/ic_launcher.xml) 同时定义彩色和单色层。应用内和桌面共用 448 像素 WebP，原始大图只在源码中交付。[Android 自适应图标说明](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)

## 生成说明

生成图使用 ImageGen，仅输入合成画面描述。以下为可复用的图标设计提示，后续使用矢量路径单独制作单色层。

> Create an original square app icon for “聚峰”, a private Android photo organizer. Deep midnight navy full-bleed background. A single centered luminous glass mountain silhouette made of three flowing translucent overlapping peaks in jade, ice white and saturated blue, with a small warm golden sun to the right of the white summit. Smooth curved contours and distinct layers at launcher size. Keep the core within a circular crop. No text, lettering, outlines, phone mockup, badges, borders or watermarks.

两组测试图均为虚构画面。第一组用于离线分类、相似图与速度测试，第二组只在模拟器交叉验证分类。真实相册 APK 中不包含这两组图。

- 第一组提示概要为三行三列无边框方形照片，分别为户外成年女性、雪山湖泊、橙子、猫、面条、城市天际线、花、成年男性自拍、汽车。模拟聊天、收据和文档由 Android Canvas 绘制。
- 第二组的完整测试素材提示如下。

> Use case: photorealistic-natural. A single square 4x4 photo contact sheet used to validate Android image recognition. Exactly FOUR columns and FOUR rows. Equal square cells meet edge-to-edge, all divisions straight at exactly 25%, 50%, and 75% of the frame. No borders, no margins, no grid lines, no gaps, no labels, no logos or text overlays, no captions. Each of these SIXTEEN separate photos is a natural casual mobile phone shot centered distinct subject with realistic color, highlights and shadow, visibly different surroundings. Everyday life in China, plausible imperfections, no advertising gloss. All people fictional adults.
> Row 1, from left to right: 1. an elderly man outdoors in gray jacket, expressive face portrait; 2. waterfall in the middle of a green rainforest; 3. pork dumplings in bamboo steamer on wooden table; 4. small fluffy corgi dog asleep curled up on blue rug.
> Row 2: 1. bright yellow sunflowers, large flower heads against green; 2. a sunset seascape looking out over the waves and sun, no buildings; 3. a Chinese pagoda temple as central subject in park; 4. subway train coming into above-ground city train station.
> Row 3: 1. adult East Asian woman in a yellow coat, three-quarter candid portrait on a city sidewalk in the rain; 2. banana and cocoa layered cake slice on a plate low light cafe; 3. vivid green parrot sitting on a tree branch with a dark background; 4. an outdoor view of potted lush green succulents filling the frame.
> Row 4: 1. a steel suspension road bridge lit up at night downtown; 2. parked red bicycle leaning by gray wall; 3. phone selfie of two smiling adults on a hike, close-up of faces with one arm reaching out towards camera; 4. a winding lake between hills under mist at dawn.
> No subject spanning cell boundaries. One perfectly square image of sixteen independent photos.
