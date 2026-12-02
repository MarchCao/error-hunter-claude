package top.haice.errorhunter.claude.data

import top.haice.errorhunter.claude.data.local.QuestionEntity
import top.haice.errorhunter.claude.data.local.ReviewStateEntity
import top.haice.errorhunter.claude.domain.QuestionSource
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.ReviewState
import top.haice.errorhunter.claude.domain.ReviewStatus
import java.time.LocalDate

fun QuestionEntity.statusEnum(): QuestionStatus = QuestionStatus.valueOf(status)

fun QuestionEntity.sourceEnum(): QuestionSource = QuestionSource.valueOf(source)

fun ReviewStateEntity.toDomain(): ReviewState = ReviewState(
    questionId = questionId,
    cycleStartDate = LocalDate.parse(cycleStartDate),
    stage = stage,
    nextReviewDate = nextReviewDate?.let { LocalDate.parse(it) },
    status = ReviewStatus.valueOf(status),
    lastReviewAt = lastReviewAt,
    stateRevision = stateRevision,
)

fun ReviewState.toEntity(): ReviewStateEntity = ReviewStateEntity(
    questionId = questionId,
    cycleStartDate = cycleStartDate.toString(),
    stage = stage,
    nextReviewDate = nextReviewDate?.toString(),
    status = status.name,
    lastReviewAt = lastReviewAt,
    stateRevision = stateRevision,
)
