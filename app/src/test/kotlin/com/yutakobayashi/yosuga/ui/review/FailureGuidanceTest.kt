package com.yutakobayashi.yosuga.ui.review

import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import org.junit.Assert.assertEquals
import org.junit.Test

class FailureGuidanceTest {
  @Test
  fun `プランを使う許可が無いときは再サインインではなく許可し直す案内にする`() {
    val guidance = Failure.Analysis(AnalysisFailure.PlanUsageNotAllowed).guidance()

    assertEquals(FailureGuidance(R.string.review_failed_plan_usage_not_allowed, opensSettings = true), guidance)
  }
}
