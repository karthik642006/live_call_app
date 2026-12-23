const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const VALID_ROOM = "H7K9M2P4";
const RECEIVER_TOKEN = "recv_abc12345";
const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Room listing is strictly denied to prevent enumeration", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection("rooms").get());
});

test("Full Phase 2 incoming call -> accept -> connect -> end lifecycle succeeds", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  const roomRef = db.collection("rooms").doc(VALID_ROOM);
  const created = new Date(Date.now() - 5000);
  const expiresAt = Date.now() + 600000;

  await assertSucceeds(roomRef.set({
    roomId: VALID_ROOM,
    callerTag: "Holo-4K9P",
    status: "WAITING",
    createdAt: created,
    updatedAt: created,
    expiresAt,
  }));

  await assertSucceeds(roomRef.update({
    offer: { type: "offer", sdp: "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\n" },
    status: "WAITING",
    updatedAt: new Date(Date.now() - 3000),
  }));

  // Receiver enters Incoming Call screen (RINGING)
  await assertSucceeds(roomRef.update({
    receiverToken: RECEIVER_TOKEN,
    status: "RINGING",
    calleeJoinedAt: new Date(Date.now() - 2500),
    updatedAt: new Date(Date.now() - 2500),
  }));

  // Different receiver token cannot hijack the call
  await assertFails(roomRef.update({
    receiverToken: "attacker_999",
    status: "ACCEPTING",
    updatedAt: new Date(Date.now() - 2000),
  }));

  // Same receiver accepts and publishes SDP answer
  await assertSucceeds(roomRef.update({
    receiverToken: RECEIVER_TOKEN,
    status: "ACCEPTING",
    updatedAt: new Date(Date.now() - 2000),
  }));

  await assertSucceeds(roomRef.update({
    receiverToken: RECEIVER_TOKEN,
    answer: { type: "answer", sdp: "v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\n" },
    status: "CONNECTING",
    updatedAt: new Date(Date.now() - 1500),
  }));

  // Connected and ICE candidate creation succeeds
  await assertSucceeds(roomRef.update({
    status: "CONNECTED",
    updatedAt: new Date(Date.now() - 1000),
  }));
  await assertSucceeds(roomRef.collection("callerCandidates").doc("cand_1").set({
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "candidate:1 1 UDP 2122252543 192.0.2.1 54400 typ host",
    createdAt: new Date(Date.now() - 500),
  }));

  // Ending locks further updates
  await assertSucceeds(roomRef.update({
    status: "ENDED",
    updatedAt: new Date(Date.now() - 100),
  }));
  await assertFails(roomRef.update({
    status: "CONNECTED",
    updatedAt: new Date(Date.now() - 50),
  }));
});

test("Rejection sets REJECTED terminal state and blocks further writes", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  const roomRef = db.collection("rooms").doc("N3P5Q7R9");
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(roomRef.set({
    roomId: "N3P5Q7R9",
    callerTag: "Holo-7M2Q",
    status: "WAITING",
    createdAt: created,
    updatedAt: created,
    expiresAt: Date.now() + 600000,
  }));

  await assertSucceeds(roomRef.update({
    receiverToken: RECEIVER_TOKEN,
    status: "RINGING",
    calleeJoinedAt: new Date(Date.now() - 2000),
    updatedAt: new Date(Date.now() - 2000),
  }));

  await assertSucceeds(roomRef.update({
    receiverToken: RECEIVER_TOKEN,
    status: "REJECTED",
    rejectedAt: new Date(Date.now() - 1000),
    updatedAt: new Date(Date.now() - 1000),
  }));

  await assertFails(roomRef.update({
    status: "CONNECTED",
    updatedAt: new Date(Date.now() - 500),
  }));
});
