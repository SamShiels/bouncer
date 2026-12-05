package main

import (
	"sync"
	"time"
)

// limiter is an in-memory per-IP rate limiter: at most minCap reports per
// rolling minute and dayCap per calendar day. It is a first line of
// defence for the HTTP surface; the authoritative per-token caps live in
// the database (dedup + distinct count) and the nightly aggregate applies
// the sybil policy over the whole raw log.
type limiter struct {
	mu     sync.Mutex
	b      map[string]*bucket
	minCap int
	dayCap int
}

type bucket struct {
	minute int64
	minCnt int
	day    string
	dayCnt int
}

func newLimiter(minCap, dayCap int) *limiter {
	return &limiter{b: make(map[string]*bucket), minCap: minCap, dayCap: dayCap}
}

// hit records a request from ip and reports whether it exceeds a cap.
func (l *limiter) hit(ip string) bool {
	now := time.Now()
	l.mu.Lock()
	b, ok := l.b[ip]
	if !ok {
		b = &bucket{}
		l.b[ip] = b
	}
	m := now.Unix() / 60
	if b.minute != m {
		b.minute, b.minCnt = m, 0
	}
	b.minCnt++
	d := now.Format("2006-01-02")
	if b.day != d {
		b.day, b.dayCnt = d, 0
	}
	b.dayCnt++
	over := b.minCnt > l.minCap || b.dayCnt > l.dayCap
	l.mu.Unlock()

	// Opportunistic pruning: drop buckets from previous days so the map
	// stays bounded by today's active IPs.
	if now.Unix()/3600 != lastPrune {
		lastPrune = now.Unix() / 3600
		l.prune(d)
	}
	return over
}

var lastPrune int64

func (l *limiter) prune(today string) {
	l.mu.Lock()
	for ip, b := range l.b {
		if b.day != today {
			delete(l.b, ip)
		}
	}
	l.mu.Unlock()
}
