package dev.vis.booru.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PostPageTest {
    private val dan = "{base}/posts.json?tags={tags}&page={page}&limit={limit}"
    private val gel = "{base}/index.php?page=dapi&s=post&q=index&json=1&tags={tags}&pid={page}&limit={limit}"

    @Test fun apiFormIsTurnedIntoTheWebPage() {
        assertEquals("{web}/posts/{id}", CustomApi.webPage("{base}/posts/{id}.json", dan))
        assertEquals("{web}/posts/{id}", CustomApi.webPage("{web}/posts/{id}.json?api_key={key}".substringBefore('?'), dan))
        assertEquals("{web}/post/show/{id}", CustomApi.webPage("{web}/post/show/{id}?format=json", dan))
    }

    @Test fun apiAddressFallsBackToTheSoftwaresPage() {
        assertEquals("{web}/index.php?page=post&s=view&id={id}", CustomApi.webPage("{base}/index.php?page=dapi&s=post&q=index&id={id}&json=1", gel))
        assertEquals("{web}/posts/{id}", CustomApi.webPage("{base}/api/posts/{id}", dan))
        assertEquals("{web}/posts/{id}", CustomApi.webPage("", dan))
    }

    @Test fun goodPagesAreKept() {
        assertEquals("{web}/index.php?page=post&s=view&id={id}", CustomApi.webPage("{web}/index.php?page=post&s=view&id={id}", gel))
        assertEquals("{web}/images/{id}", CustomApi.webPage("{web}/images/{id}", dan))
    }
}
