package moe.rukamori.archivetune.shared

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CatalogParsingSearchTest {
    @Test
    fun parsesAndroidMusicSearchIntoTopResultAndCategorizedSections() {
        val payload = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "itemSectionRenderer": {
                                "contents": [{
                                  "elementRenderer": {
                                    "newElement": {
                                      "type": {
                                        "componentType": {
                                          "model": {
                                            "musicTopResultCardShelfModel": {
                                              "shelfData": {
                                                "cardItems": [{
                                                  "headerData": {
                                                    "title": "¥$, Kanye West, Ty Dolla ${'$'}ign- CAN U BE (Best Version)",
                                                    "subtitle": "Video • Hi Bear • 3:35",
                                                    "thumbnail": { "image": { "sources": [{ "url": "https://i.ytimg.com/vi/b0aCDgDy_OE/hqdefault.jpg", "width": 400, "height": 225 }] } },
                                                    "onTap": { "innertubeCommand": { "watchEndpoint": { "videoId": "b0aCDgDy_OE", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_UGC" } } } } }
                                                  }
                                                }]
                                              }
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }
                                }]
                              }
                            },
                            ${listItem("Kanye West - can u be (feat. Travis Scott)", "Video • pjwnwjwk", videoId = "mXV9xK3qvpE", videoType = "MUSIC_VIDEO_TYPE_UGC")},
                            ${listItem("Kanye West", "Artist • 334M monthly audience", browseId = "UCRY5dYsbIN5TylSbd7gVnZg", pageType = "MUSIC_PAGE_TYPE_ARTIST")},
                            ${listItem("BACK TO ME", "Song • ¥$, Kanye West", videoId = "MiTIhSb-b2k", videoType = "MUSIC_VIDEO_TYPE_ATV")},
                            ${listItem("I Wonder", "Song • Kanye West", videoId = "MxEjnYdfLXU", videoType = "MUSIC_VIDEO_TYPE_ATV")},
                            ${listItem("Father Stretch My Hands Pt. 1", "Song • Kanye West", videoId = "_MIsk8VoNhM", videoType = "MUSIC_VIDEO_TYPE_ATV")},
                            ${listItem("BULLY", "Album • Kanye West", browseId = "MPREb_eX5Jd28E2Sf", pageType = "MUSIC_PAGE_TYPE_ALBUM")},
                            ${listItem("Y2K Pop Party", "Playlist • YouTube Music • 36 songs", browseId = "VLRDCLAK5uy_editorial", pageType = "MUSIC_PAGE_TYPE_PLAYLIST")},
                            ${listItem("DirectoryDust", "Profile • @DirectoryDust", browseId = "UCAMmD4PZHH", pageType = "MUSIC_PAGE_TYPE_USER_CHANNEL")}
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val sections = CatalogParsing.searchSections(Json.parseToJsonElement(payload))
        assertTrue(sections.isNotEmpty())
        assertEquals("Top result", sections.first().title)
        val topIds = sections.first().items.map {
            when (it) {
                is MusicCatalogItem.Track -> it.track.id
                is MusicCatalogItem.Browse -> it.id
            }
        }
        assertEquals("b0aCDgDy_OE", topIds[0])
        assertEquals("mXV9xK3qvpE", topIds[1])
        assertEquals(6, topIds.size)

        val allIds = sections.flatMap { it.items }.map {
            when (it) {
                is MusicCatalogItem.Track -> it.track.id
                is MusicCatalogItem.Browse -> it.id
            }
        }
        assertTrue("MPREb_eX5Jd28E2Sf" in allIds)
        assertFalse("VLRDCLAK5uy_editorial" in allIds)
        assertFalse("UCAMmD4PZHH" in allIds)
    }

    @Test
    fun parsesFlatWebRemixItemSectionSearchInsteadOfDroppingItems() {
        val payload = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicCardShelfRenderer": {
                                "title": { "runs": [{ "text": "CAN U BE" }] },
                                "subtitle": { "runs": [{ "text": "Video" }, { "text": " • " }, { "text": "Hi Bear" }, { "text": " • " }, { "text": "3:35" }] },
                                "onTap": { "watchEndpoint": { "videoId": "b0aCDgDy_OE" } },
                                "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/b0aCDgDy_OE/hqdefault.jpg" }] } } }
                              }
                            },
                            {
                              "itemSectionRenderer": {
                                "contents": [{
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "mXV9xK3qvpE" },
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Kanye West - can u be" }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Video" }, { "text": " • " }, { "text": "pjwnwjwk" }] } } }
                                    ]
                                  }
                                }]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val sections = CatalogParsing.searchSections(Json.parseToJsonElement(payload))
        assertEquals(1, sections.size)
        val ids = sections.first().items.map { (it as MusicCatalogItem.Track).track.id }
        assertEquals(listOf("b0aCDgDy_OE", "mXV9xK3qvpE"), ids)
    }

    private fun listItem(
        title: String,
        subtitle: String,
        videoId: String? = null,
        videoType: String? = null,
        browseId: String? = null,
        pageType: String? = null,
    ): String {
        val cmd = if (videoId != null) {
            """
            "watchEndpoint": {
              "videoId": "$videoId",
              "watchEndpointMusicSupportedConfigs": {
                "watchEndpointMusicConfig": { "musicVideoType": "${videoType ?: "MUSIC_VIDEO_TYPE_ATV"}" }
              }
            }
            """.trimIndent()
        } else {
            """
            "browseEndpoint": {
              "browseId": "$browseId",
              "browseEndpointContextSupportedConfigs": {
                "browseEndpointContextMusicConfig": { "pageType": "$pageType" }
              }
            }
            """.trimIndent()
        }
        return """
        {
          "itemSectionRenderer": {
            "contents": [{
              "elementRenderer": {
                "newElement": {
                  "type": {
                    "componentType": {
                      "model": {
                        "musicListItemWrapperModel": {
                          "musicListItemData": {
                            "title": "$title",
                            "subtitle": "$subtitle",
                            "thumbnail": { "image": { "sources": [{ "url": "https://i.ytimg.com/vi/test/hqdefault.jpg", "width": 400, "height": 225 }] } },
                            "onTap": { "innertubeCommand": { $cmd } }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }]
          }
        }
        """.trimIndent()
    }
}
