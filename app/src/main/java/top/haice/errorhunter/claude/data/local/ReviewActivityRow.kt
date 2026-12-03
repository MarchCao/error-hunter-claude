package top.haice.errorhunter.claude.data.local

/** One actual recorded attempt, not an inferred mastery score. */
data class ReviewActivityRow(val questionId:String,val result:String,val source:String,val stageBefore:Int,val stageAfter:Int,val eventId:String,val displayNo:Int?,val stemText:String,val archivedAt:Long?,val reviewedAt:Long)
