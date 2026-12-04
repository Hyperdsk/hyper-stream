@file:JvmName("UriKt")

package androidx.core.net

import android.net.Uri

/** core-ktx's String.toUri(), so extensions get a real Uri now that android.net.Uri has a desktop stand-in. */
fun String.toUri(): Uri = Uri.parse(this)
