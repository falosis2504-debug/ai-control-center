"""Scenario 10 helper: a wrapped agent and its wrapper die without reporting (SIGKILL).
Only the processes spawned here are signalled. The collector must report session.ended(PROCESS_EXITED, OBSERVED)."""
import json, os, signal, subprocess, sys, time, glob

acc = sys.argv[1]
home = os.environ["ACC_HOME"]
wrapper = subprocess.Popen([acc, "run", "--provider", "gemini-cli", "--project", os.environ.get("ACC_PROJECT", "ACC"), "--name", "gemini-sim", "--", "sleep", "300"],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
state = None
for _ in range(50):
    files = glob.glob(os.path.join(home, "state", "sessions", "gemini-cli__*.json"))
    if files:
        state = json.load(open(files[0]))
        if state.get("pid"):
            break
    time.sleep(0.2)
child = state["pid"]
os.kill(wrapper.pid, signal.SIGKILL)     # wrapper dies: no session.ended is sent
os.kill(child, signal.SIGKILL)           # the agent process dies too
wrapper.wait()
time.sleep(0.5)
print(json.dumps({"sessionId": state["sessionId"], "childPid": child, "wrapperPid": wrapper.pid}))
