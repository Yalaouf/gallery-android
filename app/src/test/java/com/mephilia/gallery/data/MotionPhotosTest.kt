package com.mephilia.gallery.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Motion Photos say where their video is in their XMP data, in two ways; both must be read exactly. */
class MotionPhotosTest {
    private val fileSize = 5_000_000L

    @Test
    fun containerDirectoryWithTheVideoLast() {
        val head = """
            <x:xmpmeta><rdf:Description GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1">
            <Container:Directory><rdf:Seq>
            <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>
            <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="1200000"/></rdf:li>
            </rdf:Seq></Container:Directory></rdf:Description></x:xmpmeta>
        """.trimIndent()
        assertEquals(MotionVideo(3_800_000, 1_200_000), MotionPhotos.locate(head, fileSize))
    }

    @Test
    fun partsAfterTheVideoAreSkipped() {
        val head = """
            <Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg" Item:Length="0"/>
            <Container:Item Item:Semantic="MotionPhoto" Item:Mime="video/mp4" Item:Length="1000000"/>
            <Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg" Item:Length="300000"/>
        """.trimIndent()
        assertEquals(MotionVideo(3_700_000, 1_000_000), MotionPhotos.locate(head, fileSize))
    }

    @Test
    fun olderMicroVideoOffset() {
        assertEquals(MotionVideo(4_000_000, 1_000_000), MotionPhotos.locate("""GCamera:MicroVideo="1" GCamera:MicroVideoOffset="1000000"""", fileSize))
        assertEquals(MotionVideo(4_500_000, 500_000), MotionPhotos.locate("<GCamera:MicroVideoOffset>500000</GCamera:MicroVideoOffset>", fileSize))
    }

    @Test
    fun ordinaryPhotosAndNonsenseAreIgnored() {
        assertNull(MotionPhotos.locate("<x:xmpmeta><rdf:Description xmp:Rating=\"0\"/></x:xmpmeta>", fileSize))
        assertNull(MotionPhotos.locate("""GCamera:MicroVideoOffset="9000000"""", fileSize))
        assertNull(MotionPhotos.locate("""<Container:Item Item:Semantic="MotionPhoto" Item:Length="0"/>""", fileSize))
        assertNull(MotionPhotos.locate("""<Container:Item Item:Semantic="MotionPhoto" Item:Length="6000000"/>""", fileSize))
    }
}
