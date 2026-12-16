package org.quantumbadger.redreader.activities

/**
 * Entry point kept for manifest parity with the original app: "load more
 * comments" opens the same thread screen focused on a comment subtree.
 * In the Rust port the expansion happens inline via /api/morechildren, so
 * this simply reuses CommentListingActivity with a commentId extra.
 */
class MoreCommentsListingActivity : CommentListingActivity()
