package io.github.iamr0s.carvex

import io.github.iamr0s.carvex.host.mixing.service.MixingBrand
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LocalVideoSourceTest {
    @Test fun xiaomiHasNoLocalProducerToDisplayASplashOrFallback() {
        assertNull(MixingBrand.forFlavor("xiaomi").localVideoSource)
    }

    @Test fun otherBrandsRetainTheirLocalDisplay() {
        MixingBrand.all.filterNot { it.id == "xiaomi" }.forEach {
            assertSame(LocalVideoDisplay, it.localVideoSource)
        }
    }
}
