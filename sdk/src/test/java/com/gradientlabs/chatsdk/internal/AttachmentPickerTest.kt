package com.gradientlabs.chatsdk.internal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentPickerTest {
    @Test
    fun acceptsImagesForImageMimeTypes() {
        assertTrue(AttachmentPicker.acceptsImages(arrayOf("image/png", "application/pdf")))
    }

    @Test
    fun acceptsImagesForCommaJoinedTypes() {
        assertTrue(AttachmentPicker.acceptsImages(arrayOf("application/pdf,image/jpeg")))
    }

    @Test
    fun acceptsImagesForImageExtensions() {
        assertTrue(AttachmentPicker.acceptsImages(arrayOf(".pdf", ".JPG")))
    }

    @Test
    fun acceptsImagesWhenAnyFileIsAllowed() {
        assertTrue(AttachmentPicker.acceptsImages(null))
        assertTrue(AttachmentPicker.acceptsImages(arrayOf("")))
        assertTrue(AttachmentPicker.acceptsImages(arrayOf("*/*")))
    }

    @Test
    fun rejectsImagesForDocumentOnlyInputs() {
        assertFalse(AttachmentPicker.acceptsImages(arrayOf("application/pdf", ".pdf")))
    }
}
