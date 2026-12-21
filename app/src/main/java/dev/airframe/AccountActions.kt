package dev.airframe

import dev.airframe.AccessProblem.Reason
import dev.airframe.wire.Wire.*
import kotlinx.serialization.Serializable

@Serializable data class ForwardingAddress(val id:String,val address:String,val status:Int,val revision:Long?){
    val active get()=status==1
    val pending get()=status==0
}

@Serializable data class TripLink(val id:String,val username:String,val status:Int,val revision:Long?){
    val connected get()=status==0
}

internal enum class ImportProvider(val label:String,val wire:Int) {
    Flighty("Flighty",5),Radar("myFlightRadar24",1),Open("OpenFlights",4),Air("App in The Air",0),
    Log("LogmyFlight",3),Jet("JetLovers",2),Memory("FlightMemory",6)
}

private val mailbox=Regex("""[A-Za-z0-9!#$%&'*+/=?^_{|}~.\-]{1,64}@[A-Za-z0-9\-]{1,63}(?:\.[A-Za-z0-9\-]{1,63})+""")
internal fun String.validAddress():Boolean{
    if(length !in 5..254 || !mailbox.matches(this))return false
    val local=substringBefore("@")
    return !local.startsWith('.') && !local.endsWith('.') && ".." !in local &&
        substringAfter("@").split('.').none{it.startsWith('-') || it.endsWith('-')}
}

private fun refuse(reason:Reason=Reason.PEOPLE_CHANGED):Nothing=throw AccessProblem(reason)
private fun Snapshot.checkOwner(owner:String){
    if(owner.isBlank() || accountId!=owner)refuse(Reason.IDENTITY)
    if(skipped>0)refuse(Reason.PARTIAL)
}
private fun Snapshot.addresses(value:String)=forwarding.filter{it.address.equals(value,true)}
internal enum class MailKind { LINK, RESEND, UNLINK, EXPORT, IMPORT }

/** Only a user-initiated action can send mail. The durable outbox never stores mail
 * requests, so a delayed response cannot lead to automatic duplicate emails. */
internal class AccountRequest(
    val owner:String,val type:MailKind,val email:String,
    val provider:ImportProvider?=null,val original:ForwardingAddress?=null,
) {
    val affectsList get()=type==MailKind.LINK || type==MailKind.UNLINK
    fun matches(s:Snapshot):Boolean {
        s.checkOwner(owner)
        return when(type){
            MailKind.LINK->s.addresses(email).size==1
            MailKind.UNLINK->s.addresses(email).isEmpty()
            else->false
        }
    }
    fun validate(s:Snapshot){
        s.checkOwner(owner)
        if(!email.validAddress() || (provider!=null)!=(type==MailKind.IMPORT))refuse()
        val found=s.addresses(email)
        when(type){
            MailKind.LINK->if(found.isNotEmpty())refuse()
            MailKind.RESEND,MailKind.UNLINK->if(original==null || found.singleOrNull()!=original ||
                type==MailKind.RESEND && !original.pending)refuse()
            else->Unit
        }
    }
    fun change(s:Snapshot,at:Long):SyncRequestProto {
        validate(s)
        val action=SyncChangeRequestProto.newBuilder().setTimestamp(stamp(at))
        when(type) {
            MailKind.LINK->action.setEmailForwardingAddAction(EmailForwardingAddAction.newBuilder().setEmail(email))
            MailKind.UNLINK->action.setEmailForwardingRemoveAction(EmailForwardingRemoveAction.newBuilder().setEmail(email))
            MailKind.RESEND->action.setResendVerificationEmail(ResendVerificationEmail.newBuilder().setEmail(email))
            else->refuse()
        }
        return SyncRequestProto.newBuilder().addChanges(action).build()
    }
}

internal class UnlinkTrip(val owner:String,val link:TripLink){
    fun matches(s:Snapshot):Boolean{
        s.checkOwner(owner)
        return s.tripit.isEmpty()
    }
    fun change(s:Snapshot,at:Long):SyncRequestProto{
        s.checkOwner(owner)
        if(s.tripit.singleOrNull()!=link || link.id.isBlank())refuse()
        return SyncRequestProto.newBuilder().addChanges(SyncChangeRequestProto.newBuilder().setTimestamp(stamp(at))
            .setDeleteTripitAccountAction(DeleteTripitAccountAction.newBuilder())).build()
    }
}

internal enum class EraseKind(val label:String,val phrase:String) {
    ALL("All Flights","DELETE ALL FLIGHTS"), RECENT("Flights Added in the Last 24 Hours","DELETE RECENT FLIGHTS"),
    ACCOUNT("Delete Your Account","DELETE MY ACCOUNT")
}

private data class AccountRow(
    val membership:String,val key:String,val manual:Boolean,val mine:Boolean,val archived:Boolean,val time:Long?,
    val notes:Ticket,val plan:SavedLeavePlan?,val departure:Long,
)
private fun Snapshot.personalRows()=flights.filter{it.user==accountId}.map{
    AccountRow(it.recordId,it.key,it.manual,it.mine,it.archived,it.addedAt,it.ticket,it.leavePlan,it.originalStart)
}.sortedBy{it.key}

/** Ephemeral confirmation only. The exact owner, membership list and input are rechecked
 * against a new full read before one irreversible action. No persistence or automatic retry. */
internal class EraseReview(source:Snapshot,val kind:EraseKind,private val opened:Long){
    val owner=source.accountId
    private val listed=source.personalRows()
    private val cutoff=if(kind==EraseKind.RECENT)opened-DAY else null
    private val known=listed.all{it.time!=null}
    private val removing=listed.filter{cutoff==null || (it.time?:Long.MIN_VALUE)>=cutoff}
    val ready=source.skipped==0 && owner.isNotBlank() && listed.distinctBy{it.key}.size==listed.size &&
        (kind==EraseKind.ACCOUNT || removing.isNotEmpty() && (kind!=EraseKind.RECENT || known))
    val explanation get()=when {
        kind==EraseKind.ACCOUNT->"This permanently removes your Flighty account and its data on every device. There is no undo."
        !known && kind==EraseKind.RECENT->"Some records lack an added date. Recent flight deletion is unavailable."
        removing.isEmpty()->"There are no matching flight records."
        else->"Permanently remove ${removing.size} flight record${if(removing.size==1)"" else "s"} from your account on every device. This includes flights you follow and archived flights. There is no undo."
    }
    fun verify(s:Snapshot,input:String,now:Long){
        s.checkOwner(owner)
        if(!ready || input!=kind.phrase || now-opened !in 0..5*MINUTE || s.personalRows()!=listed)refuse()
    }
    fun change(s:Snapshot,input:String,at:Long):SyncRequestProto{
        verify(s,input,at)
        if(kind==EraseKind.ACCOUNT)refuse()
        val request=FlightDeleteBulkChangeAction.newBuilder()
        if(cutoff!=null)request.setSince(stamp(cutoff))
        return SyncRequestProto.newBuilder().addChanges(SyncChangeRequestProto.newBuilder()
            .setTimestamp(stamp(at)).setFlightDeleteBulkChangeAction(request)).build()
    }
    fun confirmed(s:Snapshot):Boolean{
        s.checkOwner(owner)
        return kind!=EraseKind.ACCOUNT && s.personalRows()==listed.filterNot{it in removing}
    }
}
