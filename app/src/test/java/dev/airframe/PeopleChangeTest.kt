package dev.airframe

import dev.airframe.wire.Wire.*
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class PeopleChangeTest {
    private val owner="my-profile"
    private val key="other-profile"
    private val them=TravelFriend(key,"Sam","Sam Example",true,true,outgoingRevision=10)
    private val me=TravellerProfile("Z Doe","Z",11,listOf("GB"),2)
    private val state=Snapshot(accountId=owner,friends=listOf(them),profile=me)
    private val auth="fake-account"
    private fun fail(action:()->Any?)=runCatching{action()}.exceptionOrNull() as AccessProblem

    @Test fun otherClientWinsAndTargetsAreAlwaysRevalidated(){
        val hide=PeopleChange.Friend(owner,them,FriendChoice.Hidden(true))
        val change=hide.build(state,18000).changesList.single()
        assertEquals(key,change.connectedFriendRelationshipHideChangeAction.otherUserId)
        assertTrue(change.connectedFriendRelationshipHideChangeAction.hidingMyFlights)
        assertFalse(hide.reflected(state))
        assertTrue(hide.reflected(state.copy(friends=listOf(them.copy(outgoingHidden=true)))))
        for(p in listOf(them.copy(outgoingRevision=1000),them.copy(outgoingManaging=true),them.copy(sends=false))) {
            assertEquals(AccessProblem.Reason.PEOPLE_CHANGED,fail{hide.build(state.copy(friends=listOf(p)),18000)}.reason)
        }
        assertEquals(AccessProblem.Reason.IDENTITY,fail{hide.build(state.copy(accountId="another"),18000)}.reason)
        val remove=PeopleChange.Friend(owner,them,FriendChoice.Remove)
        assertTrue(remove.build(state,19000).changesList.single().hasConnectedFriendRelationshipRevokeChangeAction())
        assertFalse(remove.reflected(state))
        assertTrue(remove.reflected(state.copy(friends=emptyList())))
        val alert=PeopleChange.Friend(owner,them,FriendChoice.Alerts(FriendAlerts(3,true)))
        val request=alert.build(state,20000).changesList.single().connectedFriendPushSettingChangeAction
        assertEquals(key,request.followedUserId)
        assertEquals(3,request.tier)
        assertTrue(request.newFlightAlert)
    }

    @Test fun profileUpdatesOnlyEditedValuesAndCannotEraseAnUnknownCountryFormat(){
        val rename=PeopleChange.Profile(owner,me,"Zed Doe","Zed",me.countries)
        val field=rename.build(state,8000).changesList.single().profileUpdateDetailsAction
        assertEquals("Zed Doe",field.fullName)
        assertEquals("Zed",field.firstName)
        assertFalse(rename.reflected(state))
        assertTrue(rename.reflected(state.copy(profile=me.copy(name="Zed Doe",first="Zed"))))
        val add=PeopleChange.Profile(owner,me,me.name,me.first,listOf("GB","DE"))
        assertEquals(listOf("GB","DE"),add.build(state,8000).changesList.single().userDetailsUpdateAction.passportsList)
        val unknown=travellerProfile(null,"Z",RemoteUserDetails.newBuilder().addPassports("unknown").build())
        assertFalse(unknown.countriesEditable)
        assertTrue(runCatching{PeopleChange.Profile(owner,unknown,"Z","Z",listOf("GB"))
            .build(state.copy(profile=unknown),1000)}.isFailure)
        val photo=PeopleChange.Profile(owner,me,me.name,me.first,me.countries,remove=true)
        assertTrue(photo.build(state,8000).changesList.single().hasProfileRemoveAvatarAction())
    }

    @Test fun invitationsStayOnFlightyAndAcceptanceChecksBothIdentityAndExpiration(){
        assertNull(invitationCode("https://flighty.com.malicious.invalid/invite/test-code"))
        assertNull(invitationCode("https://bad@flighty.com/invite/test-code"))
        assertNull(invitationCode("http://flighty.com/invite/test-code"))
        assertNull(invitationCode("https://flighty.com/share/test-code"))
        assertNull(invitationCode("https://flighty.com/invite/abc%2Fdef"))
        assertEquals("test-code",invitationCode("https://flighty.com/invite/test-code?src=abc"))
        val server=MockWebServer()
        server.use{
            val api=FlightService(CoreTest.shared,server.url("/"),now={10_000L})
            fun preview(id:String,name:String="Lee")=server.enqueue(MockResponse().setBody(Buffer().write(
                ConnectedFriendsInviteLinkLookupResponseProto.newBuilder().setProfile(
                    RemoteProfile.newBuilder().setId(id).setFirstName(name)).setStatus(0)
                    .setExpiresAt(stamp(30_000)).build().toByteArray())))
            preview("new")
            val invite=api.invitePreview(auth,"https://flighty.com/invite/sample")
            assertEquals("Lee",invite.name)
            assertNull(invite.issue(10_000,owner))
            assertNotNull(invite.issue(30_001,owner))
            assertNotNull(invite.issue(1000,"new"))
            assertEquals("GET",server.takeRequest().method)
            preview("replaced")
            assertEquals(AccessProblem.Reason.PEOPLE_CHANGED,fail{api.join(auth,invite,state)}.reason)
            assertEquals("GET",server.takeRequest().method)
            assertEquals(2,server.requestCount)
            preview("new")
            server.enqueue(MockResponse().setBody(Buffer().write(ConnectedFriendsInviteLinkAcceptResponseProto
                .newBuilder().setStatus(0).build().toByteArray())))
            api.join(auth,invite,state)
            assertEquals("GET",server.takeRequest().method)
            val sent=server.takeRequest()
            assertEquals("/v1/connected-friends/invite-links/sample/accept",sent.path)
            assertEquals("POST",sent.method)
            assertEquals(0L,sent.bodySize)
            assertEquals(AccessProblem.Reason.NOT_OWNED,fail{api.portrait(auth,state,"unrelated")}.reason)
            assertEquals(4,server.requestCount)
        }
    }
}
