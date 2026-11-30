import React, { useState } from "react";
import { Link, useLocation } from "react-router-dom";
import { api } from "../api.js";

export default function VerifyEmail() {
  const { hash } = useLocation();
  const token = new URLSearchParams(hash.slice(1)).get("token");
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [submitting, setSubmitting] = useState(false);

  const confirm = async () => {
    setSubmitting(true);
    setError("");
    try {
      const result = await api.post("/auth/verify-email", { token });
      setMessage(result.message);
    } catch (e) {
      setError(e.message || "Could not verify your email. Try again.");
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <main className="auth-page-container">
      <section className="auth-form-panel" aria-labelledby="verify-email-title">
        <div className="auth-form-header">
          <h2 id="verify-email-title">Verify your email</h2>
          {message && <p role="status">{message}</p>}
          {!token && <p>Open the link from your verification email, or sign in to request a new one.</p>}
        </div>
        <div className="auth-form">
          {error && <p role="alert">{error}</p>}
          {token && !message && (
            <button className="auth-submit-btn" type="button" onClick={confirm} disabled={submitting}>
              {submitting ? "Verifying…" : "Verify email"}
            </button>
          )}
          <Link to="/login">Go to sign in</Link>
        </div>
      </section>
    </main>
  );
}
