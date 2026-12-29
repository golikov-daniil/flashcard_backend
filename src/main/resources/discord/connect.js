const form = document.querySelector("#sign-in");
const status = document.querySelector("#status");
const result = document.querySelector("#result");
const code = document.querySelector("#code");
const submit = form.querySelector("button");
const fragment = new URLSearchParams(location.hash.slice(1));
const discordUserId = fragment.get("discordUserId") || "";
const challenge = fragment.get("challenge") || "";

form.addEventListener("submit", async (event) => {
  event.preventDefault();
  submit.disabled = true;
  status.textContent = "";
  try {
    const credentials = Object.fromEntries(new FormData(form));
    const login = await fetch("/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(credentials)
    });
    form.elements.password.value = "";
    if (login.status === 401) {
      status.textContent = "Check your Flashcard username and password and try again.";
      return;
    }
    if (!login.ok) throw new Error("Sign-in failed");
    const { token } = await login.json();
    const response = await fetch("/discord/link-code", {
      method: "POST",
      headers: { "Content-Type": "application/json", "Authorization": "Bearer " + token },
      body: JSON.stringify({ discordUserId, challenge })
    });
    if (response.status === 410) {
      status.textContent = "This link expired or was already used. Run /link in Discord for a new one.";
      return;
    }
    if (!response.ok) throw new Error("Code request failed");
    code.textContent = (await response.json()).code;
    history.replaceState(null, "", location.pathname);
    form.hidden = true;
    result.hidden = false;
    document.querySelector("#copy").focus();
  } catch {
    status.textContent = "Flashcard could not create a link code. Try again.";
  } finally {
    form.elements.password.value = "";
    submit.disabled = false;
  }
});

document.querySelector("#copy").addEventListener("click", async () => {
  try {
    await navigator.clipboard.writeText(code.textContent);
    status.textContent = "Code copied.";
  } catch {
    status.textContent = "Select and copy the code above.";
  }
});

if (/^[0-9]{1,20}$/.test(discordUserId) && /^[a-f0-9]{32}$/.test(challenge)) {
  form.hidden = false;
} else {
  status.textContent = "Run /link in Discord and open the Connect Flashcard button.";
}
