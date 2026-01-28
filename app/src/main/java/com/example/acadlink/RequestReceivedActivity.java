package com.example.acadlink;

import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RequestReceivedActivity (modified to add date headers grouped as Today/Yesterday/dd MMM yyyy)
 *
 * NOTE: I kept everything else the same and added grouping + header views.
 */
public class RequestReceivedActivity extends AppCompatActivity {

    private static final String TAG = "RequestReceived";
    private RecyclerView rv;
    private RequestsAdapter adapter;
    private final List<RequestItem> items = new ArrayList<>();

    private String currentUid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_request_received);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        ImageButton back = findViewById(R.id.toolbarBackBtn);
        if (back != null) back.setOnClickListener(v -> finish());

        TextView title = findViewById(R.id.toolbarTitleTv);
        if (title != null) title.setText("Requests Received");

        rv = findViewById(R.id.rv_requests_received);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RequestsAdapter();
        rv.setAdapter(adapter);

        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            currentUid = FirebaseAuth.getInstance().getCurrentUser().getUid();
            loadReceivedRequests();
        } else {
            Toast.makeText(this, "Please sign in", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Loads downloadRequestsReceived/<currentUid> and resolves requester display names BEFORE
     * populating the adapter. This prevents the temporary display of registration-number-like
     * requester names followed by an update to the human name.
     *
     * Strategy:
     *  - Count total requests.
     *  - Create a temp list with placeholders at exact positions so ordering is preserved.
     *  - For each request:
     *      - If stored requesterName looks good -> place it immediately in temp.
     *      - Else -> fetch Users/{uid} once (singleValue) and populate temp[index] in callback.
     *  - When all async lookups complete (or immediately if none required), copy temp -> items and notify adapter.
     */
    private void loadReceivedRequests() {
        DatabaseReference ref = FirebaseDatabase.getInstance()
                .getReference("downloadRequestsReceived")
                .child(currentUid);
        ref.addValueEventListener(new ValueEventListener() {
            @Override public void onDataChange(@NonNull DataSnapshot snapshot) {
                items.clear();
                try {
                    // First count total number of request entries to preserve ordering.
                    int total = 0;
                    for (DataSnapshot projectSnap : snapshot.getChildren()) {
                        for (DataSnapshot reqSnap : projectSnap.getChildren()) {
                            total++;
                        }
                    }

                    if (total == 0) {
                        // nothing to show
                        adapter.rebuildAndNotify();
                        return;
                    }

                    // temp list with exact positions (preserve ordering)
                    final List<RequestItem> temp = new ArrayList<>(total);
                    for (int i = 0; i < total; i++) temp.add(null);

                    final int[] idxCounter = new int[]{0};    // to track insertion index
                    final int[] pending = new int[]{0};       // number of outstanding async user lookups

                    for (DataSnapshot projectSnap : snapshot.getChildren()) {
                        String projId = projectSnap.getKey();
                        for (DataSnapshot reqSnap : projectSnap.getChildren()) {
                            final int index = idxCounter[0]++;

                            final RequestItem r = new RequestItem();
                            r.projectId = projId;
                            r.requesterUid = safeString(reqSnap.child("requesterUid").getValue());
                            String requesterNameFromDb = safeString(reqSnap.child("requesterName").getValue());
                            r.requesterName = requesterNameFromDb;
                            r.projectTitle = safeString(reqSnap.child("projectTitle").getValue());
                            r.status = safeString(reqSnap.child("status").getValue());
                            r.requestedAt = reqSnap.child("requestedAt").getValue(); // keep original
                            // If timestamp missing, attempt "timestamp" fallback
                            if (r.requestedAt == null) r.requestedAt = reqSnap.child("timestamp").getValue();

                            // If the stored name is missing or looks like a registration number, fetch Users/{uid}
                            if ((requesterNameFromDb == null || requesterNameFromDb.trim().isEmpty()) ||
                                    looksLikeRegisterNumber(requesterNameFromDb)) {

                                // If requesterUid is missing, fallback immediately
                                if (r.requesterUid == null || r.requesterUid.trim().isEmpty()) {
                                    r.requesterName = firstNonEmpty(requesterNameFromDb, "Unknown");
                                    temp.set(index, r);
                                    continue;
                                }

                                pending[0]++;

                                final int fIndex = index;
                                final String originalDbName = requesterNameFromDb;

                                DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("Users").child(r.requesterUid);
                                userRef.addListenerForSingleValueEvent(new ValueEventListener() {
                                    @Override public void onDataChange(@NonNull DataSnapshot snapUser) {
                                        try {
                                            String name = firstNonEmpty(
                                                    val(snapUser, "fullName"),
                                                    val(snapUser, "displayName"),
                                                    val(snapUser, "studentName"),
                                                    combine(val(snapUser, "firstName"), val(snapUser, "lastName")),
                                                    val(snapUser, "userName"),
                                                    val(snapUser, "username"),
                                                    val(snapUser, "name"),
                                                    deriveNameFromEmail(val(snapUser, "email"))
                                            );
                                            if (isBlankOrNA(name) || looksLikeRegisterNumber(name)) {
                                                // fallback to email-derived pretty name or DB value
                                                String fallback = deriveNameFromEmail(val(snapUser, "email"));
                                                name = firstNonEmpty(fallback, originalDbName, "Unknown");
                                            }
                                            r.requesterName = firstNonEmpty(name, originalDbName, "Unknown");
                                        } catch (Exception e) {
                                            r.requesterName = firstNonEmpty(originalDbName, "Unknown");
                                        } finally {
                                            temp.set(fIndex, r);
                                            pending[0]--;
                                            // When last pending resolved, publish the list
                                            if (pending[0] == 0) {
                                                items.clear();
                                                for (RequestItem it : temp) if (it != null) items.add(it);
                                                runOnUiThread(() -> adapter.rebuildAndNotify());
                                            }
                                        }
                                    }

                                    @Override public void onCancelled(@NonNull DatabaseError error) {
                                        // on failure, use stored DB name or Unknown
                                        r.requesterName = firstNonEmpty(originalDbName, "Unknown");
                                        temp.set(fIndex, r);
                                        pending[0]--;
                                        if (pending[0] == 0) {
                                            items.clear();
                                            for (RequestItem it : temp) if (it != null) items.add(it);
                                            runOnUiThread(() -> adapter.rebuildAndNotify());
                                        }
                                    }
                                });
                            } else {
                                // Good name available in DB: use it directly
                                temp.set(index, r);
                            }
                        }
                    }

                    // If there were no async lookups required, publish immediately.
                    if (pending[0] == 0) {
                        items.clear();
                        for (RequestItem it : temp) if (it != null) items.add(it);
                        adapter.rebuildAndNotify();
                    }

                } catch (Exception e) {
                    Log.e(TAG, "parse error", e);
                    adapter.rebuildAndNotify();
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    /** Fetch Users/{uid} and try to get a proper display name, then update the corresponding list item. */
    private void fetchRequesterProfileAndUpdate(String uid, int index) {
        if (uid == null || uid.trim().isEmpty()) return;
        try {
            DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("Users").child(uid);
            userRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override public void onDataChange(@NonNull DataSnapshot snap) {
                    try {
                        String name = firstNonEmpty(
                                val(snap, "fullName"),
                                val(snap, "displayName"),
                                val(snap, "studentName"),
                                combine(val(snap, "firstName"), val(snap, "lastName")),
                                val(snap, "userName"),
                                val(snap, "username"),
                                val(snap, "name"),
                                deriveNameFromEmail(val(snap, "email"))
                        );
                        if (isBlankOrNA(name) || looksLikeRegisterNumber(name)) {
                            // fallback to email-derived pretty name
                            name = deriveNameFromEmail(val(snap, "email"));
                        }
                        final String finalName = (name == null || name.trim().isEmpty()) ? null : name.trim();
                        // update model + UI safely
                        if (index >= 0 && index < items.size()) {
                            RequestItem it = items.get(index);
                            if (it != null) {
                                it.requesterName = firstNonEmpty(finalName, it.requesterName, "Unknown");
                                runOnUiThread(() -> {
                                    try { adapter.notifyItemChanged(index); } catch (Exception ignored) {}
                                });
                            }
                        }
                    } catch (Exception ignored) {}
                }
                @Override public void onCancelled(@NonNull DatabaseError error) {}
            });
        } catch (Exception ignored) {}
    }

    private static class RequestItem {
        String requesterUid;
        String requesterName;
        String projectId;
        String projectTitle;
        String status;
        Object requestedAt;
    }

    /**
     * Adapter now supports simple headers. It builds an internal display list with header entries
     * derived from items[] grouped by date label. The underlying items[] list is unchanged and
     * indices stored in DisplayEntry.itemIndex point back to that original list.
     */
    private class RequestsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int TYPE_HEADER = 0;
        private static final int TYPE_ITEM = 1;

        private final List<DisplayEntry> display = new ArrayList<>();

        // Helper: rebuild display list from items
        private void rebuildDisplay() {
            display.clear();
            if (items.isEmpty()) return;

            // Build grouping map based on formatted date label (newest first: preserve order of items which was set by loader)
            Map<String, List<Integer>> grouped = new LinkedHashMap<>();
            for (int i = 0; i < items.size(); i++) {
                RequestItem it = items.get(i);
                long ts = 0L;
                try {
                    if (it.requestedAt instanceof Number) ts = ((Number) it.requestedAt).longValue();
                    else if (it.requestedAt instanceof String) ts = Long.parseLong(((String) it.requestedAt).trim());
                } catch (Exception ignored) {}
                String label = formatDateLabelForGrouping(ts);
                // if label is empty, collapse to a single empty group (so label could be "")
                if (!grouped.containsKey(label)) grouped.put(label, new ArrayList<>());
                grouped.get(label).add(i);
            }

            // Insert groups into display list in the same order as grouped map
            for (Map.Entry<String, List<Integer>> e : grouped.entrySet()) {
                String lbl = e.getKey();
                // Add header if label non-empty (we still add even if empty to keep grouping consistent)
                DisplayEntry header = new DisplayEntry();
                header.isHeader = true;
                header.headerLabel = lbl;
                header.itemIndex = -1;
                display.add(header);
                for (Integer idx : e.getValue()) {
                    DisplayEntry de = new DisplayEntry();
                    de.isHeader = false;
                    de.headerLabel = null;
                    de.itemIndex = idx;
                    display.add(de);
                }
            }
        }

        /**
         * New public helper that must be called instead of overriding notifyDataSetChanged().
         * Rebuilds the display list and then triggers the real (final) notifyDataSetChanged().
         */
        public void rebuildAndNotify() {
            rebuildDisplay();
            // call the real notifyDataSetChanged on the superclass
            super.notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            DisplayEntry de = display.get(position);
            return de.isHeader ? TYPE_HEADER : TYPE_ITEM;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == TYPE_HEADER) {
                // create the small wrap_content pill
                TextView tv = makeDateHeaderView(null);

                // create a full-width container that centers the pill horizontally
                LinearLayout container = new LinearLayout(parent.getContext());
                RecyclerView.LayoutParams parentParams = new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                parentParams.setMargins(0, dp(8), 0, dp(6));
                container.setLayoutParams(parentParams);
                container.setOrientation(LinearLayout.VERTICAL);
                container.setGravity(Gravity.CENTER_HORIZONTAL);

                container.addView(tv);

                return new HeaderVH(container);
            } else {
                View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_request_received, parent, false);
                return new VH(v);
            }
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holderBase, int position) {
            DisplayEntry de = display.get(position);
            if (de.isHeader) {
                HeaderVH h = (HeaderVH) holderBase;
                String text = de.headerLabel != null ? de.headerLabel : "";
                h.tv.setText(text);
            } else {
                VH holder = (VH) holderBase;
                RequestItem r = items.get(de.itemIndex);
                holder.realIndex = de.itemIndex; // store original items[] index

                // show requester name as "Request from: <name>" (matches reference)
                holder.tvFrom.setText("Request from: " + (r.requesterName != null ? r.requesterName : "Unknown"));
                holder.tvMsg.setText("Has Requested to Download Your Project");
                holder.tvTitle.setText("Title : " + (r.projectTitle != null ? r.projectTitle : "N/A"));
                holder.tvStatus.setText("Status: " + (r.status != null ? r.status : "Pending"));

                boolean isPending = "Pending".equalsIgnoreCase(r.status) || r.status == null || r.status.isEmpty();

                // Accept/Reject should only be visible when pending
                holder.btnAccept.setVisibility(isPending ? View.VISIBLE : View.GONE);
                holder.btnReject.setVisibility(isPending ? View.VISIBLE : View.GONE);

                // IMPORTANT: uploader (receiver) page must NOT show download button for themselves.
                // The download action should appear only in the requester's "Requests Sent" UI.
                holder.btnDownloadAllowed.setVisibility(View.GONE);

                // Accept handler: immediately disable both buttons & update UI locally
                holder.btnAccept.setOnClickListener(v -> {
                    // immediate UI feedback: disable both buttons
                    holder.btnAccept.setEnabled(false);
                    holder.btnReject.setEnabled(false);
                    holder.btnAccept.setAlpha(0.5f);
                    holder.btnReject.setAlpha(0.5f);

                    // set local state & update status text immediately
                    String oldStatus = r.status != null ? r.status : "Pending";
                    r.status = "Accepted";
                    holder.tvStatus.setText("Status: Accepted");
                    holder.btnAccept.setVisibility(View.GONE);
                    holder.btnReject.setVisibility(View.GONE);

                    // perform DB update; pass realIndex (items[] index) rather than adapter position
                    updateStatusForRequest(r, "Accepted", holder.realIndex, oldStatus);
                });

                // Reject handler: same UX as accept (disable, update local UI)
                holder.btnReject.setOnClickListener(v -> {
                    holder.btnAccept.setEnabled(false);
                    holder.btnReject.setEnabled(false);
                    holder.btnAccept.setAlpha(0.5f);
                    holder.btnReject.setAlpha(0.5f);

                    String oldStatus = r.status != null ? r.status : "Pending";
                    r.status = "Rejected";
                    holder.tvStatus.setText("Status: Rejected");
                    holder.btnAccept.setVisibility(View.GONE);
                    holder.btnReject.setVisibility(View.GONE);

                    updateStatusForRequest(r, "Rejected", holder.realIndex, oldStatus);
                });

                // The download button is intentionally not wired for uploader's view.
                holder.btnDownloadAllowed.setOnClickListener(v -> {
                    // safety fallback in case visibility was toggled externally
                    Toast.makeText(RequestReceivedActivity.this, "This action is for the requester only.", Toast.LENGTH_SHORT).show();
                });
            }
        }

        @Override
        public int getItemCount() {
            return display.size();
        }

        class VH extends RecyclerView.ViewHolder {
            TextView tvFrom, tvMsg, tvTitle, tvStatus;
            MaterialButton btnAccept, btnReject, btnDownloadAllowed;
            int realIndex = -1; // index in items[]

            VH(View v) {
                super(v);
                tvFrom = v.findViewById(R.id.tv_request_from);
                tvMsg = v.findViewById(R.id.tv_request_message);
                tvTitle = v.findViewById(R.id.tv_project_title);
                tvStatus = v.findViewById(R.id.tv_status);
                btnAccept = v.findViewById(R.id.btn_accept);
                btnReject = v.findViewById(R.id.btn_reject);
                btnDownloadAllowed = v.findViewById(R.id.btn_download_allowed);
            }
        }

        class HeaderVH extends RecyclerView.ViewHolder {
            TextView tv;
            HeaderVH(View v) {
                super(v);
                // If we were passed the container, pick its first child as the TextView pill
                if (v instanceof ViewGroup && ((ViewGroup) v).getChildCount() > 0
                        && ((ViewGroup) v).getChildAt(0) instanceof TextView) {
                    tv = (TextView) ((ViewGroup) v).getChildAt(0);
                } else if (v instanceof TextView) {
                    tv = (TextView) v;
                } else {
                    // fallback to avoid NPEs (shouldn't happen)
                    tv = new TextView(v.getContext());
                    tv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        }

        private class DisplayEntry {
            boolean isHeader;
            String headerLabel;
            int itemIndex;
        }
    }

    /**
     * Update status in both inbox (received) and sent nodes.
     * If update fails, revert the local item status and notify adapter.
     *
     * @param r older item (already updated locally by caller)
     * @param newStatus new status to write
     * @param position index into items[] (NOT adapter position) used to revert UI on failure
     * @param oldStatus original status before change (used to revert on failure)
     */
    private void updateStatusForRequest(RequestItem r, String newStatus, int position, String oldStatus) {
        if (r == null || r.projectId == null || r.requesterUid == null) return;

        String requesterUid = r.requesterUid;
        String projectId = r.projectId;
        String uploaderUid = currentUid;

        Map<String, Object> updates = new java.util.HashMap<>();
        updates.put("status", newStatus);
        updates.put("decisionAt", ServerValue.TIMESTAMP);

        // Update received inbox node
        DatabaseReference inboxRef = FirebaseDatabase.getInstance()
                .getReference("downloadRequestsReceived")
                .child(uploaderUid)
                .child(projectId)
                .child(requesterUid);

        // Update sent node for requester
        DatabaseReference sentRef = FirebaseDatabase.getInstance()
                .getReference("downloadRequestsSent")
                .child(requesterUid)
                .child(projectId);

        inboxRef.updateChildren(updates)
                .addOnSuccessListener(u -> {
                    sentRef.updateChildren(updates)
                            .addOnSuccessListener(u2 -> {
                                Toast.makeText(RequestReceivedActivity.this, "Request " + newStatus, Toast.LENGTH_SHORT).show();
                                // after success, refresh adapter to update any headers if needed
                                try { adapter.rebuildAndNotify(); } catch (Exception ignored) {}
                            })
                            .addOnFailureListener(e2 -> {
                                // revert local if sent update fails
                                Toast.makeText(RequestReceivedActivity.this, "Failed to update sent record: " + e2.getMessage(), Toast.LENGTH_SHORT).show();
                                if (position >= 0 && position < items.size()) {
                                    RequestItem ri = items.get(position);
                                    ri.status = oldStatus;
                                    runOnUiThread(() -> adapter.rebuildAndNotify());
                                }
                            });
                })
                .addOnFailureListener(e -> {
                    // revert local on failure
                    Toast.makeText(RequestReceivedActivity.this, "Failed to update request: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    if (position >= 0 && position < items.size()) {
                        RequestItem ri = items.get(position);
                        ri.status = oldStatus;
                        runOnUiThread(() -> adapter.rebuildAndNotify());
                    }
                });
    }

    // ----------------- Helpers added to improve displayed requester name -----------------

    private static String safeString(Object o) {
        try { return o == null ? null : String.valueOf(o); } catch (Exception e) { return null; }
    }

    private static boolean notEmpty(String s) { return s != null && !s.trim().isEmpty() && !"null".equalsIgnoreCase(s.trim()); }
    private static boolean isBlankOrNA(String s) { return (s == null || s.trim().isEmpty() || "N/A".equalsIgnoreCase(s.trim())); }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return null;
        for (String s : vals) {
            if (s != null && !s.trim().isEmpty() && !"null".equalsIgnoreCase(s.trim())) return s.trim();
        }
        return null;
    }

    private static String combine(String a, String b) {
        if (!notEmpty(a) && !notEmpty(b)) return null;
        return (notEmpty(a) ? a.trim() : "") + (notEmpty(a) && notEmpty(b) ? " " : "") + (notEmpty(b) ? b.trim() : "");
    }

    private static String deriveNameFromEmail(String email) {
        try {
            if (email == null) return null;
            if (!email.contains("@")) return email;
            String local = email.substring(0, email.indexOf('@'));
            String[] parts = local.split("[^A-Za-z0-9]+");
            StringBuilder b = new StringBuilder();
            for (String p : parts) {
                if (p.isEmpty()) continue;
                b.append(Character.toUpperCase(p.charAt(0)));
                if (p.length() > 1) b.append(p.substring(1).toLowerCase());
                b.append(' ');
            }
            String out = b.toString().trim();
            return out.isEmpty() ? email : out;
        } catch (Exception e) {
            return email != null ? email : null;
        }
    }

    /** Heuristic: detect register-number-looking strings (no spaces, has digits, length 5-20, mostly alnum, often uppercase). */
    private static boolean looksLikeRegisterNumber(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.contains("@")) return false;
        if (t.contains(" ")) return false;
        int len = t.length();
        if (len < 5 || len > 20) return false;

        int digits = 0, letters = 0, others = 0, lowers = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isDigit(c)) digits++;
            else if (Character.isLetter(c)) {
                letters++;
                if (Character.isLowerCase(c)) lowers++;
            } else if (c == '_' || c == '-' || c == '.') {
                // allowed
            } else {
                others++;
            }
        }
        if (others > 0) return false;
        if (digits == 0) return false;
        if (lowers == 0 && digits >= 2) return true;
        return digits >= 3 && digits >= letters;
    }

    private static String val(DataSnapshot s, String key) {
        try { Object v = s.child(key).getValue(); return v == null ? null : String.valueOf(v).trim(); }
        catch (Exception e) { return null; }
    }

    // ------------------ Date header helpers ------------------
    // Create a pill-style TextView (centered) with full white text (0xFFFFFFFF).
    private TextView makeDateHeaderView(String label) {
        TextView tv = new TextView(this);

        // Keep TextView WRAP_CONTENT; do not set MATCH_PARENT here.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tv.setLayoutParams(lp);

        int padH = dp(14);
        int padV = dp(6);
        tv.setPadding(padH, padV, padH, padV);

        tv.setText(label != null ? label : "");
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        tv.setTextColor(0xFFFFFFFF); // full white
        tv.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(50));
        bg.setColor(Color.parseColor("#03A9F4"));
        tv.setBackground(bg);

        return tv;
    }

    private String formatDateLabelForGrouping(long tsMillis) {
        if (tsMillis <= 0) return "";
        Calendar target = Calendar.getInstance();
        target.setTimeInMillis(tsMillis);

        Calendar now = Calendar.getInstance();

        // reset to midnight for comparison
        Calendar tMid = (Calendar) target.clone();
        tMid.set(Calendar.HOUR_OF_DAY, 0);
        tMid.set(Calendar.MINUTE, 0);
        tMid.set(Calendar.SECOND, 0);
        tMid.set(Calendar.MILLISECOND, 0);

        Calendar nMid = (Calendar) now.clone();
        nMid.set(Calendar.HOUR_OF_DAY, 0);
        nMid.set(Calendar.MINUTE, 0);
        nMid.set(Calendar.SECOND, 0);
        nMid.set(Calendar.MILLISECOND, 0);

        long diff = nMid.getTimeInMillis() - tMid.getTimeInMillis();
        long days = diff / (24L * 60L * 60L * 1000L);

        if (days == 0) return "Today";
        if (days == 1) return "Yesterday";

        java.util.Date d = new java.util.Date(tsMillis);
        SimpleDateFormat sdf = new SimpleDateFormat("dd MMM yyyy", Locale.getDefault());
        return sdf.format(d);
    }

    private int dp(int value) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(value * density);
    }

    // ----------------------------------------------------------------------------------------

}
