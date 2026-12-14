package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class DraftStateTest {
    @Test fun savedDraftIsNotRestoredAfterCrash() {
        val state = DraftState("original","already saved",saving=true)
        assertEquals(DraftState("fresh",""),state.recover("already saved","fresh"))
    }
    @Test fun shareDuringSaveGetsSeparateDraft() {
        val state = DraftState("original","old",saving=true).withShare("new",true)
        assertEquals(DraftState("fresh","new"),state.recover("old","fresh"))
    }
    @Test fun failedInsertRestoresBothDraftAndShare() {
        val state = DraftState("original","old","new",true)
        assertEquals(DraftState("original","old\n\nnew"),state.recover(null,"fresh"))
    }
    @Test fun conflictingOldIdNeverOverwritesSavedRecord() {
        val state = DraftState("original","changed","extra",true)
        assertEquals(DraftState("fresh","changed\n\nextra"),state.recover("old","fresh"))
    }
    @Test fun normalShareAppendsAndRetainsIdentity() {
        assertEquals(DraftState("id","a\n\nb"),DraftState("id","a").withShare("b",false))
    }
}
