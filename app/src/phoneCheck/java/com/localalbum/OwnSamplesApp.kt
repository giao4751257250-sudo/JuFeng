package com.localalbum

import com.localalbum.data.MediaReader
import com.localalbum.data.Photo

/**
 * 本包没有相册读取权限。只有本包写入 MediaStore 且位于唯一测试目录的自有图片可参与测试。
 * 不改变 fullAccess()，完整权限保护始终生效。这段代码不会编入用户的相册应用。
 */
class OwnSamplesApp : AlbumApp() {
    override val media: MediaReader by lazy {
        object : MediaReader(this@OwnSamplesApp) {
            override fun hasAccess() = packageName == "com.localalbum.phonecheck" && !super.hasAccess()
            override suspend fun snapshot(includeQuarantine: Boolean): List<Photo> {
                check(hasAccess())
                val folder = getSharedPreferences("fixture", MODE_PRIVATE).getString("path", null)
                    ?: return emptyList()
                check(folder.matches(Regex("Pictures/JuFengProof_[a-f0-9-]{36}/")))
                return readDirectory(includeQuarantine,
                    "owner_package_name = ? AND relative_path = ?", arrayOf(packageName, folder))
            }
        }
    }
}
