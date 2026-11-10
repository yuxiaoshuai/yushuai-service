/**
 * Owns seats, host permissions, ready state, and room revisions. Concurrent commands must be serialized per room; clients never assign seats or authorize themselves.
 */
package com.yushuai.yushuai_service.online.room;
