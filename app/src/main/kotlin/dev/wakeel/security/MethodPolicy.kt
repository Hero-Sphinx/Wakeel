package dev.wakeel.security

/**
 * The scope each gRPC method needs, and whether it changes anything (changes are always audited).
 * A method missing from this table is refused: deny by default.
 */
object MethodPolicy {
    data class Rule(val scope: Scope, val writes: Boolean, val needsBusiness: Boolean = true)

    private val rules: Map<String, Rule> = buildMap {
        fun r(method: String, scope: Scope, writes: Boolean = false, needsBusiness: Boolean = true) =
            put("wakeel.$method", Rule(scope, writes, needsBusiness))
        r("Scheduling/GetBusiness", Scope.PUBLIC_READ)
        r("Scheduling/ListServices", Scope.PUBLIC_READ)
        r("Scheduling/ListStaff", Scope.PUBLIC_READ)
        r("Scheduling/ListHours", Scope.PUBLIC_READ)
        r("Scheduling/FindSlots", Scope.PUBLIC_READ)
        r("Scheduling/Book", Scope.BOOK, writes = true)
        r("Scheduling/GetBooking", Scope.MANAGE_BOOKING)
        r("Scheduling/Reschedule", Scope.MANAGE_BOOKING, writes = true)
        r("Scheduling/Cancel", Scope.MANAGE_BOOKING, writes = true)
        r("Scheduling/ListBookings", Scope.OWNER)
        r("Scheduling/OwnerCancel", Scope.OWNER, writes = true)
        r("Scheduling/SaveService", Scope.OWNER, writes = true)
        r("Scheduling/SetHours", Scope.OWNER, writes = true)
        r("Waitlist/Join", Scope.WAITLIST, writes = true)
        r("Waitlist/ViewOffer", Scope.OFFER)
        r("Waitlist/ClaimOffer", Scope.OFFER, writes = true)
        r("Waitlist/List", Scope.OWNER)
        r("Waitlist/Remove", Scope.OWNER, writes = true)
        r("Approvals/Propose", Scope.PROPOSE, writes = true)
        r("Approvals/List", Scope.OWNER)
        r("Approvals/Decide", Scope.OWNER, writes = true)
        r("Notify/List", Scope.OWNER)
        r("Owner/Audit", Scope.OWNER)
        r("Owner/Summary", Scope.OWNER)
        r("Directory/Resolve", Scope.DIRECTORY, needsBusiness = false)
    }

    fun ruleFor(fullMethodName: String): Rule? = rules[fullMethodName]
    val methods: Set<String> get() = rules.keys
}
