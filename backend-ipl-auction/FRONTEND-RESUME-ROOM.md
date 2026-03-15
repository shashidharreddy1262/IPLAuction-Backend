# Frontend: Add "Resume room" as auctioneer

The backend now persists room state and restores it when you call `GET /api/rooms/{roomId}/state` or join via WebSocket. So the auctioneer can reopen an existing room.

## Backend behavior (already implemented)

- **GET /api/rooms/{roomId}/state**  
  If the room is not in memory (e.g. after server restart), the backend loads state from the DB and returns it. So "Resume room" with an existing `roomId` works.

- **JOIN /app/rooms/{roomId}/join**  
  If the room is not in memory, the backend restores it from DB first, then processes the join (auctioneer or participant).

## Frontend change: Add "Resume room"

On **LandingPage** (or your main entry screen), add a third path next to "Create room" and "Join room":

1. **"Resume room"** (or "Reopen as auctioneer")
   - Input: **Room ID** (the same code you get when creating a room, e.g. `53c4a6cd`) and **Your name** (auctioneer name).
   - On submit: navigate to  
     **`/room/{roomId}?role=auctioneer&name={encodedName}`**  
     using the same route and query params you use when creating a room.

2. **Example flow**
   - User clicks "Resume room".
   - Modal or form: "Enter room ID" and "Your name (auctioneer)".
   - User enters `53c4a6cd` and `Admin`.
   - Submit → `navigate(\`/room/53c4a6cd?role=auctioneer&name=Admin\`)`.

3. **No new API**
   - Reuse the same **room page** that handles `role=auctioneer` and `roomId` from the URL. That page already connects via WebSocket and sends JOIN with `role: 'AUCTIONEER'`. The backend will restore the room from DB if needed and attach the auctioneer to that room.

### Minimal code idea (React)

```tsx
// Add state for resume flow
const [resumeRoomId, setResumeRoomId] = useState('');
const [resumeName, setResumeName] = useState('');

// Resume handler
const handleResumeRoom = useCallback(() => {
  const trimmed = resumeRoomId.trim();
  const name = resumeName.trim();
  if (!trimmed || !name) return;
  const encodedName = encodeURIComponent(name);
  navigate(`/room/${trimmed}?role=auctioneer&name=${encodedName}`);
}, [resumeRoomId, resumeName, navigate]);

// In JSX: add a section or modal
// - Input for room ID (value={resumeRoomId}, onChange=...)
// - Input for name (value={resumeName}, onChange=...)
// - Button "Resume as auctioneer" onClick={handleResumeRoom}
```

Optional: before navigating, call `GET /api/rooms/{roomId}/state` to check the room exists and show an error if it returns 404.

---

## Join / Rejoin for participants

Participants use the **same** "Join room" flow to join for the first time or to **rejoin** a room they left (e.g. next day, after closing the tab). No separate "Resume" is needed.

**Backend:** When a participant rejoins with the **same room ID and same team name**, the backend reuses the existing team (no duplicate team entry). Room state is restored from DB if the server was restarted.

**Frontend UX:** Make it clear that Join also means Rejoin:

1. **Label**  
   Use **"Join / Rejoin room"** (or keep "Join room" and add the helper text below).

2. **Helper text in the join modal**  
   Add a short line so participants know they can come back later:

   - *"Enter the room ID and your team name. You can also use this to rejoin a paused or saved auction—use the same room ID and team name."*

   Or shorter:

   - *"Same room ID + team name lets you rejoin later."*

**Summary**

| Who          | Action           | When to use                          |
|-------------|------------------|--------------------------------------|
| Auctioneer  | **Resume room**  | Reopen an existing room as host      |
| Participant | **Join / Rejoin room** | First time join or come back later (same room ID + team name) |
